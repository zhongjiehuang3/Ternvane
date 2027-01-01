package uk.employment.radar.source;

import uk.employment.radar.model.Db;

import java.io.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;

import static uk.employment.radar.model.Db.*;

public final class AccountsBulk {
    private static final Pattern ENTRY =
            Pattern.compile(
                    "(?i)^Prod\\d+_[0-9]+_([A-Z0-9]{8})_(\\d{8})([^/]*?)\\.(html?|xhtml|xml|ixbrl|xbrl|zip)$");
    private static final Pattern REVISION = Pattern.compile("(?i)_revised_(\\d{8,14})");
    private static final int MAX_DOCUMENT = 24 * 1024 * 1024;
    private final Db db;
    private final Official official;

    public AccountsBulk(Db db, Official official) {
        this.db = db;
        this.official = official;
    }

    public record Targets(Set<String> numbers, String fingerprint) {}

    public record Scan(
            long total,
            long selected,
            long parsed,
            long skipped,
            long documents,
            long newReports) {}

    public Targets targets() throws SQLException {
        var numbers =
                db.read(
                        c -> {
                            Set<String> result = new TreeSet<>();
                            try (var s =
                                            prepare(
                                                    c,
                                                    "SELECT DISTINCT company_number FROM company_identity_matches WHERE company_number IS NOT NULL");
                                    var rows = s.executeQuery()) {
                                while (rows.next()) result.add(rows.getString(1));
                            }
                            return result;
                        });
        var set =
                new Targets(
                        numbers, hash(String.join(",", numbers) + "|" + AccountsParser.VERSION));
        if (!numbers.isEmpty()) {
            db.transaction(
                    c -> {
                        if (number(
                                        c,
                                        "SELECT COUNT(*) FROM accounts_batches WHERE target_hash=?",
                                        set.fingerprint)
                                > 0) {
                            return null;
                        }
                        long batch =
                                1
                                        + number(
                                                c,
                                                "SELECT COALESCE(MAX(batch_id),0) FROM accounts_batches");
                        update(
                                c,
                                "INSERT INTO accounts_batches VALUES(?,?,?)",
                                set.fingerprint,
                                batch,
                                AccountsParser.VERSION);
                        var known = new HashSet<String>();
                        try (var st = prepare(c, "SELECT company_number FROM accounts_targets");
                                var rs = st.executeQuery()) {
                            while (rs.next()) known.add(rs.getString(1));
                        }
                        try (var add =
                                c.prepareStatement("INSERT INTO accounts_targets VALUES(?,?)")) {
                            int pending = 0;
                            for (String n : numbers) {
                                if (!known.contains(n)) {
                                    SponsorRegister.batch(add, n, batch);
                                    if (++pending % 1000 == 0) add.executeBatch();
                                }
                            }
                            add.executeBatch();
                        }
                        return null;
                    });
        }
        return set;
    }

    public boolean needs(Official.FileRef file, Targets targets) throws SQLException {
        return !targets.numbers.isEmpty()
                && db.read(
                                c ->
                                        number(
                                                c,
                                                "SELECT COUNT(*) FROM accounts_scans WHERE file_id=? AND target_hash=?",
                                                file.id(),
                                                targets.fingerprint))
                        == 0;
    }

    public Scan scan(Official.FileRef file, Targets targets, Official.Progress progress)
            throws IOException, SQLException {
        long entries = 0, selected = 0, parsed = 0, skipped = 0, docs = 0, reports = 0;
        // A prior validated scan already covered all companies up to its batch.
        long last =
                db.read(
                        c ->
                                number(
                                        c,
                                        """
            SELECT COALESCE(MAX(b.batch_id),0) FROM accounts_scans s JOIN accounts_batches b ON b.target_hash=s.target_hash
            WHERE s.file_id=? AND b.parser_version=?
            """,
                                        file.id(),
                                        AccountsParser.VERSION));
        Set<String> required =
                last == 0
                        ? targets.numbers
                        : db.read(
                                c -> {
                                    var set = new HashSet<String>();
                                    for (var row :
                                            rows(
                                                    c,
                                                    "SELECT company_number FROM accounts_targets WHERE first_batch>?",
                                                    last)) {
                                        if (targets.numbers.contains(str(row, "company_number"))) {
                                            set.add(str(row, "company_number"));
                                        }
                                    }
                                    return set;
                                });
        boolean verified = last == 0;
        try (var zip =
                        new ZipFile(
                                (verified ? official.verified(file) : official.local(file))
                                        .toFile());
                var c = db.open()) {
            c.setAutoCommit(false);
            try {
                var members = zip.entries();
                while (members.hasMoreElements()) {
                    var member = members.nextElement();
                    if (member.isDirectory()) continue;
                    String filename = member.getName().replaceFirst(".*/", "");
                    var match = ENTRY.matcher(filename);
                    if (!match.matches()) continue;
                    if (++entries % 3000 == 0 && db.config.mysql) {
                        progress.report(
                                "parsing accounts " + file.version(),
                                file.size(),
                                file.size(),
                                entries);
                    }
                    String number = match.group(1).toUpperCase(Locale.ROOT);
                    if (!required.contains(number)) continue;
                    if (!verified) {
                        official.verified(file);
                        verified = true;
                    }
                    selected++;
                    String end = match.group(2);
                    end = end.substring(0, 4) + "-" + end.substring(4, 6) + "-" + end.substring(6);
                    try {
                        LocalDate.parse(end);
                    } catch (DateTimeException invalid) {
                        skipped++;
                        continue;
                    }
                    String extension = match.group(4).toLowerCase(Locale.ROOT);
                    String revision = null;
                    var revised = REVISION.matcher(match.group(3));
                    if (revised.find()) revision = revised.group(1);
                    boolean fact = false;
                    if (extension.equals("zip")) {
                        if (member.getSize() > MAX_DOCUMENT) {
                            skipped++;
                            continue;
                        }
                        try (var nested = new ZipInputStream(zip.getInputStream(member))) {
                            int inside = 0;
                            ZipEntry entry;
                            while ((entry = nested.getNextEntry()) != null) {
                                if (++inside > 80) {
                                    throw new IOException(
                                            "Accounts ZIP package contains too many members");
                                }
                                if (entry.isDirectory()
                                        || !entry.getName()
                                                .toLowerCase(Locale.ROOT)
                                                .matches(".*\\.(html?|xhtml|xml|ixbrl|xbrl)$")) {
                                    nested.closeEntry();
                                    continue;
                                }
                                byte[] document = limited(nested);
                                docs++;
                                var report =
                                        process(
                                                c,
                                                file,
                                                member.getName() + "!" + entry.getName(),
                                                document,
                                                number,
                                                end,
                                                revision);
                                reports += report.inserted;
                                fact |= report.available;
                                nested.closeEntry();
                            }
                        }
                    } else {
                        if (member.getSize() > MAX_DOCUMENT) {
                            skipped++;
                            continue;
                        }
                        try (var input =
                                new CheckedInputStream(zip.getInputStream(member), new CRC32())) {
                            byte[] document = limited(input);
                            if (member.getCrc() != input.getChecksum().getValue()) {
                                throw new IOException("Accounts member CRC mismatch");
                            }
                            docs++;
                            var report =
                                    process(
                                            c,
                                            file,
                                            member.getName(),
                                            document,
                                            number,
                                            end,
                                            revision);
                            reports += report.inserted;
                            fact = report.available;
                        }
                    }
                    if (fact) {
                        parsed++;
                    } else {
                        skipped++;
                    }
                }
                if (entries < db.config.integer("accounts.minimum.entries", 50)) {
                    throw new IOException("Accounts archive lacks expected instance documents");
                }
                if (reports > 0) {
                    update(c, "DELETE FROM system_settings WHERE setting_key='market.dirty'");
                    update(
                            c,
                            "INSERT INTO system_settings VALUES ('market.dirty','true',?)",
                            now());
                }
                update(
                        c,
                        "INSERT INTO accounts_scans VALUES (?,?,?,?,?,?,?,?)",
                        file.id(),
                        targets.fingerprint,
                        now(),
                        entries,
                        selected,
                        parsed,
                        skipped,
                        reports);
                if (last == 0) {
                    update(
                            c,
                            "UPDATE source_files SET status='PROCESSED',records_count=?,detail=? WHERE id=?",
                            entries,
                            "Matched files "
                                    + selected
                                    + " · supported facts "
                                    + parsed
                                    + " · no facts or skipped "
                                    + skipped,
                            file.id());
                }
                c.commit();
            } catch (IOException | SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
        return new Scan(entries, selected, parsed, skipped, docs, reports);
    }

    private record Processed(boolean available, long inserted) {}

    private Processed process(
            Connection c,
            Official.FileRef file,
            String member,
            byte[] bytes,
            String number,
            String end,
            String revision)
            throws IOException, SQLException {
        String digest = HexFormat.of().formatHex(sha256().digest(bytes));
        var reports = AccountsParser.parse(bytes, member, number, end);
        long inserted = 0;
        for (var r : reports) {
            String docKey =
                    hash(
                            number
                                    + "|"
                                    + digest
                                    + "|"
                                    + r.start()
                                    + "|"
                                    + r.end()
                                    + "|"
                                    + r.scope()
                                    + "|"
                                    + r.currency()
                                    + "|"
                                    + AccountsParser.VERSION);
            var known =
                    one(
                            c,
                            "SELECT id,available_on FROM financial_reports WHERE document_key=?",
                            docKey);
            String availableOn = file.day();
            String filedOn = r.filedOn();
            if (filedOn != null && filedOn.compareTo(availableOn) > 0) filedOn = null;
            String[] filingRange = filingWindow(file);
            if (filedOn == null && filingRange[0] != null && filingRange[0].equals(filingRange[1])) {
                filedOn = filingRange[0];
            }
            if (known != null) {
                if (availableOn.compareTo(str(known, "available_on")) < 0) {
                    update(
                            c,
                            "UPDATE financial_reports SET available_on=?,file_id=?,source_id=?,"
                                    + "archive_member=?,filing_from=?,filing_to=?,filed_on=? WHERE id=?",
                            availableOn,
                            file.id(),
                            file.source(),
                            member,
                            filingRange[0],
                            filingRange[1],
                            filedOn,
                            id(known, "id"));
                }
                continue;
            }
            long report =
                    insert(
                            c,
                            """
                    INSERT INTO financial_reports(document_key,source_id,company_number,file_id,archive_member,available_on,
                    filing_from,filing_to,filed_on,period_start,period_end,scope,currency,document_sha,revision,reporting_role,parser_version,provenance)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """,
                            docKey,
                            file.source(),
                            number,
                            file.id(),
                            member,
                            availableOn,
                            filingRange[0],
                            filingRange[1],
                            filedOn,
                            r.start(),
                            r.end(),
                            r.scope(),
                            r.currency(),
                            digest,
                            revision,
                            r.comparative() ? "COMPARATIVE" : "PRIMARY",
                            AccountsParser.VERSION,
                            encode(r.provenance()));
            var args = new ArrayList<>();
            args.add(report);
            for (String metric : AccountsParser.METRICS) args.add(r.metrics().get(metric));
            update(
                    c,
                    "INSERT INTO financial_metrics VALUES (" + marks(args.size()) + ")",
                    args.toArray());
            if (r.wageReference() != null) {
                update(
                        c,
                        "INSERT INTO salary_metrics VALUES (?,?,?)",
                        report,
                        r.wageReference(),
                        "annual-wages-1");
            }
            inserted++;
        }
        return new Processed(!reports.isEmpty(), inserted);
    }

    private static byte[] limited(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_DOCUMENT + 1);
        if (bytes.length > MAX_DOCUMENT) {
            throw new IOException("Accounts instance document exceeds the parser size limit");
        }
        return bytes;
    }

    static String[] filingWindow(Official.FileRef file) {
        LocalDate pub = LocalDate.parse(file.day());
        if (file.source().equals("accounts")) {
            return new String[] {
                pub.minusDays(pub.getDayOfWeek() == DayOfWeek.TUESDAY ? 3 : 1).toString(),
                pub.minusDays(1).toString()
            };
        }
        YearMonth month = Official.coveredMonth(file.version());
        return month == null
                ? new String[] {null, null}
                : new String[] {month.atDay(1).toString(), month.atEndOfMonth().toString()};
    }
}
