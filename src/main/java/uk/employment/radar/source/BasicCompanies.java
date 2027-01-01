package uk.employment.radar.source;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import uk.employment.radar.model.Db;
import uk.employment.radar.model.Text;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;

import static uk.employment.radar.model.Db.*;
import static uk.employment.radar.source.SponsorRegister.batch;

public final class BasicCompanies {
    public static final String VERSION = "identity-1";
    private static final Pattern NUMBER = Pattern.compile("[A-Z0-9]{8}");
    private static final List<String> REQUIRED =
            List.of(
                    "CompanyName",
                    "CompanyNumber",
                    "RegAddress.PostTown",
                    "RegAddress.County",
                    "RegAddress.PostCode",
                    "CompanyCategory",
                    "CompanyStatus",
                    "IncorporationDate",
                    "DissolutionDate",
                    "Accounts.AccountCategory",
                    "Accounts.NextDueDate",
                    "Accounts.LastMadeUpDate",
                    "SICCode.SicText_1",
                    "PreviousName_1.CompanyName");
    private static final CSVFormat FORMAT =
            CSVFormat.DEFAULT.builder().setHeader().setIgnoreSurroundingSpaces(true).get();
    private static final DateTimeFormatter UK_DAY = DateTimeFormatter.ofPattern("dd/MM/uuuu");
    private final Db db;
    private final Official official;

    public BasicCompanies(Db db, Official official) {
        this.db = db;
        this.official = official;
    }

    private record Target(
            long id, String name, Text.Legal legal, String town, String county, Ballot ballot) {}

    public record Candidate(
            String number,
            String name,
            String locality,
            String method,
            double confidence,
            boolean eligible) {}

    public record Decision(
            String number, String method, Double confidence, List<Candidate> candidates) {}

    private static final Comparator<Candidate> ORDER =
            Comparator.comparingDouble(Candidate::confidence)
                    .reversed()
                    .thenComparing(Candidate::number);

    public static final class Ballot {
        private final List<Candidate> candidates = new ArrayList<>(4);

        public void offer(Candidate candidate) {
            for (int i = 0; i < candidates.size(); i++) {
                Candidate existing = candidates.get(i);
                if (!existing.number.equals(candidate.number)) continue;
                if (ORDER.compare(candidate, existing) >= 0) return;
                candidates.remove(i);
                break;
            }
            candidates.add(candidate);
            candidates.sort(ORDER);
            if (candidates.size() > 4) candidates.removeLast();
        }

        public Decision decision() {
            List<Candidate> options = List.copyOf(candidates);
            if (options.isEmpty()) return new Decision(null, "UNMATCHED", null, options);
            Candidate high = options.getFirst();
            if (options.size() > 1
                    && high.confidence - options.get(1).confidence < .075
                    && (high.confidence >= .90 || options.get(1).confidence >= .80)) {
                return new Decision(null, "CONFLICT", high.confidence, options);
            }
            if (!high.eligible) return new Decision(null, "REVIEW", high.confidence, options);
            return new Decision(high.number, high.method, high.confidence, options);
        }
    }

    public record Result(
            long inspected,
            long malformed,
            long targets,
            long matched,
            long review,
            boolean changed) {}

    private record Input(Official.FileRef file, Path path) {}

    @FunctionalInterface
    private interface CompanyRow {
        void accept(CSVRecord row, Official.FileRef file) throws SQLException;
    }

    public Result match(List<Official.FileRef> files, Official.Progress progress)
            throws IOException, SQLException {
        if (files.isEmpty()) return new Result(0, 0, 0, 0, 0, false);
        List<Input> inputs = new ArrayList<>();
        for (var file : files) inputs.add(new Input(file, official.verified(file)));
        var current =
                db.read(
                        c ->
                                one(
                                        c,
                                        "SELECT published_on FROM sponsor_snapshots WHERE valid=1 ORDER BY published_on DESC LIMIT 1"));
        if (current == null) return new Result(0, 0, 0, 0, 0, false);
        String observed = str(current, "published_on");
        String release = files.getFirst().day();
        String available = observed.compareTo(release) > 0 ? observed : release;
        String signature =
                hash(
                        files.stream()
                                .map(Official.FileRef::hash)
                                .sorted()
                                .reduce("", (a, b) -> a + b));
        boolean full =
                db.read(
                        c -> {
                            var last =
                                    one(
                                            c,
                                            "SELECT setting_value FROM system_settings WHERE setting_key='identity.basic_signature'");
                            return last == null || !signature.equals(str(last, "setting_value"));
                        });
        var targets = new LinkedHashMap<Long, Target>();
        var existing = new HashSet<String>();
        var reviews = new HashMap<Long, String>();
        var byName = new HashMap<String, List<Target>>();
        var fuzzy = new HashMap<String, List<Target>>();
        db.read(
                c -> {
                    try (var st =
                                    prepare(
                                            c,
                                            """
                    SELECT o.id,o.name,o.town,o.county,im.company_number,ir.org_id AS reviewed,ir.company_number AS reviewed_number
                    FROM sponsor_roster r JOIN organisations o ON o.id=r.org_id
                    LEFT JOIN company_identity_matches im ON im.org_id=r.org_id AND im.end_on IS NULL
                    LEFT JOIN identity_reviews ir ON ir.org_id=r.org_id AND ir.reviewed_on=(SELECT MAX(reviewed_on)
                     FROM identity_reviews h WHERE h.org_id=r.org_id AND h.reviewed_on<=?)
                    WHERE r.end_on IS NULL AND (?=1 OR im.org_id IS NULL OR (ir.org_id IS NOT NULL AND (ir.reviewed_on>im.start_on OR im.method NOT IN ('MANUAL','MANUAL_REJECTED')
                      OR im.company_number<>ir.company_number OR (im.company_number IS NULL AND ir.company_number IS NOT NULL)
                      OR (im.company_number IS NOT NULL AND ir.company_number IS NULL))))
                    """,
                                            db.config.today().toString(),
                                            full ? 1 : 0);
                            var rs = st.executeQuery()) {
                        while (rs.next()) {
                            long id = rs.getLong(1);
                            String name = rs.getString(2);
                            var target =
                                    new Target(
                                            id,
                                            name,
                                            Text.legal(name),
                                            Text.norm(rs.getString(3)),
                                            Text.norm(rs.getString(4)),
                                            new Ballot());
                            targets.put(id, target);
                            String old = rs.getString(5);
                            if (old != null) existing.add(old);
                            if (rs.getObject(6) != null) {
                                String choice = rs.getString(7);
                                reviews.put(id, choice);
                                if (choice != null) existing.add(choice);
                                continue;
                            }
                            byName.computeIfAbsent(
                                            target.legal.core(), ignored -> new ArrayList<>())
                                    .add(target);
                            String prefix = Text.prefix(target.legal.core());
                            if (!prefix.isEmpty() && !target.town.isEmpty()) {
                                fuzzy.computeIfAbsent(
                                                target.town + "|" + prefix,
                                                ignored -> new ArrayList<>())
                                        .add(target);
                            }
                        }
                    }
                    return null;
                });
        if (targets.isEmpty() && !full) return new Result(0, 0, 0, 0, 0, false);
        // The first pass retains only bounded candidate evidence. A second streaming pass persists
        // relevant company profiles.
        Scan audit =
                scan(
                        inputs,
                        progress,
                        "matching company names",
                        (row, file) -> {
                            String number =
                                    value(row, "CompanyNumber").trim().toUpperCase(Locale.ROOT);
                            String name = value(row, "CompanyName");
                            Text.Legal legal = Text.legal(name);
                            String officialTown = value(row, "RegAddress.PostTown");
                            String town = Text.norm(officialTown);
                            String county = Text.norm(value(row, "RegAddress.County"));
                            var exact = byName.get(legal.core());
                            if (exact != null) {
                                for (var target : exact) {
                                    boolean sameTown = !town.isEmpty() && town.equals(target.town);
                                    boolean sameCounty =
                                            !county.isEmpty() && county.equals(target.county);
                                    target.ballot.offer(
                                            evaluate(
                                                    target.name,
                                                    target.legal,
                                                    number,
                                                    name,
                                                    legal,
                                                    officialTown,
                                                    sameTown,
                                                    sameCounty));
                                }
                            }
                            if (legal.core().length() >= 7 && !town.isEmpty()) {
                                var pool = fuzzy.get(town + "|" + Text.prefix(legal.core()));
                                if (pool != null && pool.size() < 75) {
                                    for (var target : pool) {
                                        if (legal.core().equals(target.legal.core())) continue;
                                        double similarity =
                                                Text.similarity(target.legal.core(), legal.core());
                                        if (similarity >= .87) {
                                            target.ballot.offer(
                                                    new Candidate(
                                                            number,
                                                            name,
                                                            officialTown,
                                                            "FUZZY_GEOGRAPHIC",
                                                            .48 + .35 * similarity,
                                                            false));
                                        }
                                    }
                                }
                            }
                            for (int i = 1; i <= 10; i++) {
                                String previous = value(row, "PreviousName_" + i + ".CompanyName");
                                if (previous.isEmpty()) {
                                    if (i == 1) break;
                                    continue;
                                }
                                var historical = byName.get(Text.legal(previous).core());
                                if (historical != null) {
                                    for (var target : historical) {
                                        boolean sameTown =
                                                !town.isEmpty() && town.equals(target.town);
                                        target.ballot.offer(
                                                new Candidate(
                                                        number,
                                                        name,
                                                        officialTown,
                                                        "PREVIOUS_NAME",
                                                        sameTown ? .87 : .66,
                                                        false));
                                    }
                                }
                            }
                        });
        long count = audit.rows;
        if (audit.invalid > Math.max(3, Math.min(1000, count / 10000))) {
            throw new IOException("Too many malformed rows in the official company CSV");
        }
        if (count - audit.invalid < db.config.integer("basic.minimum.rows", 1_000_000)) {
            throw new IOException("Basic data did not reach its minimum row count");
        }
        var decisions = new LinkedHashMap<Long, Decision>();
        for (var target : targets.values()) {
            var choice =
                    reviews.containsKey(target.id)
                            ? new Decision(
                                    reviews.get(target.id),
                                    reviews.get(target.id) == null ? "MANUAL_REJECTED" : "MANUAL",
                                    reviews.get(target.id) == null ? null : 1.0,
                                    List.of())
                            : target.ballot.decision();
            decisions.put(target.id, choice);
            if (choice.number != null) existing.add(choice.number);
            for (var candidate : choice.candidates) existing.add(candidate.number);
        }
        // Hold profiles only for one batch at a time. The source remains immutable while the write
        // transaction is open.
        try (var c = db.open()) {
            c.setAutoCommit(false);
            try {
                var writer = new Profiles(c, db, release);
                scan(
                        inputs,
                        (stage, bytes, total, rows) -> {},
                        "writing company profiles",
                        (row, file) -> {
                            String number =
                                    value(row, "CompanyNumber").trim().toUpperCase(Locale.ROOT);
                            if (existing.contains(number)) writer.add(row, file, number);
                        });
                writer.close();
                update(c, "DELETE FROM system_settings WHERE setting_key='market.index'");
                update(c, "DELETE FROM system_settings WHERE setting_key='market.dirty'");
                update(c, "INSERT INTO system_settings VALUES ('market.dirty','true',?)", now());
                publishMatches(c, files.getFirst().id(), available, decisions, reviews.keySet());
                for (var file : files) {
                    update(
                            c,
                            "UPDATE source_files SET status='PROCESSED',records_count=?,detail=? WHERE id=?",
                            files.size() == 1 ? count : null,
                            "Skipped "
                                    + audit.invalid
                                    + " malformed CSV records across this release",
                            file.id());
                }
                update(
                        c,
                        "DELETE FROM system_settings WHERE setting_key IN ('identity.basic_signature','identity.basic_rows')");
                update(
                        c,
                        "INSERT INTO system_settings VALUES('identity.basic_signature',?,?),('identity.basic_rows',?,?)",
                        signature,
                        now(),
                        Long.toString(count),
                        now());
                c.commit();
            } catch (IOException | SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
        long match = decisions.values().stream().filter(d -> d.number != null).count();
        long review =
                decisions.values().stream()
                        .filter(d -> d.method.equals("REVIEW") || d.method.equals("CONFLICT"))
                        .count();
        return new Result(count, audit.invalid, targets.size(), match, review, true);
    }

    public static Candidate evaluate(
            String targetName,
            Text.Legal target,
            String companyNumber,
            String name,
            Text.Legal company,
            String town,
            boolean sameTown,
            boolean sameCounty) {
        boolean exact = Text.key(targetName).equals(Text.key(name));
        boolean sameFull = target.full().equals(company.full());
        boolean sameSuffix = !target.suffix().isEmpty() && target.suffix().equals(company.suffix());
        boolean geographic = sameTown || sameCounty;
        double locality = sameTown ? .04 : sameCounty ? .02 : 0;
        if (exact && (sameSuffix || geographic)) {
            return new Candidate(
                    companyNumber, name, town, "EXACT_LEGAL_NAME", .958 + locality, true);
        }
        if ((sameFull || (sameSuffix && target.core().equals(company.core()))) && geographic) {
            return new Candidate(
                    companyNumber, name, town, "NORMALISED_GEOGRAPHIC", .92 + locality, true);
        }
        if (target.suffix().isEmpty() && sameTown && company.core().length() >= 8) {
            return new Candidate(companyNumber, name, town, "SUFFIX_GEOGRAPHIC_REVIEW", .88, false);
        }
        return new Candidate(companyNumber, name, town, "NAME_REVIEW", .71 + locality, false);
    }

    private void publishMatches(
            Connection c, long source, String day, Map<Long, Decision> decisions, Set<Long> manual)
            throws SQLException {
        try (var stage = c.prepareStatement("INSERT INTO identity_work VALUES (?,?,?,?,?,?,?)")) {
            int written = 0;
            for (var entry : decisions.entrySet()) {
                Decision decision = entry.getValue();
                String effective =
                        manual.contains(entry.getKey()) ? db.config.today().toString() : day;
                batch(
                        stage,
                        entry.getKey(),
                        effective,
                        decision.number,
                        decision.method,
                        decision.confidence,
                        encode(decision.candidates),
                        source);
                if (++written % 1200 == 0) stage.executeBatch();
            }
            stage.executeBatch();
        }
        update(
                c,
                """
                DELETE FROM identity_work WHERE EXISTS (
                 SELECT 1 FROM company_identity_matches old WHERE old.org_id=identity_work.org_id AND old.end_on IS NULL
                 AND old.method=identity_work.method AND (old.company_number=identity_work.company_number
                  OR (old.company_number IS NULL AND identity_work.company_number IS NULL))
                 AND old.candidates=identity_work.candidates
                )
                """);
        update(
                c,
                """
                INSERT INTO identity_events(org_id,event_on,event_type,text_before,text_after,file_id)
                SELECT old.org_id,w.start_on,'IDENTITY_CHANGED',old.company_number,w.company_number,w.file_id
                FROM company_identity_matches old JOIN identity_work w ON w.org_id=old.org_id
                WHERE old.end_on IS NULL AND (old.company_number<>w.company_number
                 OR (old.company_number IS NULL AND w.company_number IS NOT NULL)
                 OR (old.company_number IS NOT NULL AND w.company_number IS NULL))
                """);
        update(
                c,
                """
                DELETE FROM company_identity_matches WHERE end_on IS NULL AND EXISTS (
                  SELECT 1 FROM identity_work w WHERE w.org_id=company_identity_matches.org_id
                  AND w.start_on=company_identity_matches.start_on
                )
                """);
        if (db.config.mysql) {
            update(
                    c,
                    """
                UPDATE company_identity_matches old JOIN identity_work w ON w.org_id=old.org_id
                SET old.end_on=w.start_on WHERE old.end_on IS NULL
                """);
        } else {
            update(
                    c,
                    """
                UPDATE company_identity_matches SET end_on=(SELECT w.start_on FROM identity_work w WHERE w.org_id=company_identity_matches.org_id)
                WHERE end_on IS NULL AND EXISTS (SELECT 1 FROM identity_work w WHERE w.org_id=company_identity_matches.org_id)
                """);
        }
        update(
                c,
                """
                INSERT INTO company_identity_matches(org_id,start_on,end_on,company_number,method,confidence,candidates,match_version,file_id)
                SELECT org_id,start_on,NULL,company_number,method,confidence,candidates,?,file_id FROM identity_work
                """,
                VERSION);
        update(c, "DROP " + (db.config.mysql ? "TEMPORARY " : "") + "TABLE identity_work");
    }

    private static final class Profiles implements AutoCloseable {
        private final Connection c;
        private final Db db;
        private final String day;
        private final PreparedStatement write;
        private int pending;

        Profiles(Connection c, Db db, String day) throws SQLException {
            this.c = c;
            this.db = db;
            this.day = day;
            // Temporary tables keep staged writes invisible until the profile and match transaction
            // commits.
            update(
                    c,
                    db.config.mysql
                            ? "DROP TEMPORARY TABLE IF EXISTS profile_work, identity_work"
                            : "DROP TABLE IF EXISTS temp.profile_work");
            if (!db.config.mysql) update(c, "DROP TABLE IF EXISTS temp.identity_work");
            update(
                    c,
                    db.config.mysql
                            ? "CREATE TEMPORARY TABLE profile_work LIKE company_profile_history"
                            : "CREATE TEMP TABLE profile_work AS SELECT * FROM company_profile_history WHERE 1=0");
            if (!db.config.mysql) {
                update(
                        c,
                        "CREATE UNIQUE INDEX temp.profile_work_primary ON profile_work(company_number,start_on)");
            }
            update(
                    c,
                    """
                    CREATE TEMPORARY TABLE identity_work(org_id BIGINT PRIMARY KEY,start_on VARCHAR(10),company_number VARCHAR(12),
                     method VARCHAR(32),confidence DOUBLE,candidates TEXT,file_id BIGINT)
                    """);
            write =
                    c.prepareStatement(
                            db.ignore() + " INTO profile_work VALUES (" + marks(21) + ")");
        }

        void add(CSVRecord row, Official.FileRef file, String number) throws SQLException {
            var address = new LinkedHashMap<String, String>();
            for (String field :
                    List.of(
                            "CareOf",
                            "POBox",
                            "AddressLine1",
                            "AddressLine2",
                            "PostTown",
                            "County",
                            "Country",
                            "PostCode")) {
                String value = Text.tidy(value(row, "RegAddress." + field));
                if (!value.isEmpty()) address.put(field, value);
            }
            Map<String, String> sics = new LinkedHashMap<>();
            for (int i = 1; i <= 4; i++) {
                String sic = Text.tidy(value(row, "SICCode.SicText_" + i));
                if (sic.matches("\\d{5}( - .+)?")) {
                    sics.putIfAbsent(
                            sic.substring(0, 5), sic.length() > 8 ? sic.substring(8) : sic);
                }
            }
            String main = sics.isEmpty() ? "" : sics.keySet().iterator().next();
            List<Map<String, Object>> previous = new ArrayList<>();
            for (int i = 1; i <= 10; i++) {
                String name = Text.tidy(value(row, "PreviousName_" + i + ".CompanyName"));
                if (!name.isEmpty()) {
                    previous.add(
                            object(
                                    "name",
                                    name,
                                    "changedOn",
                                    day(value(row, "PreviousName_" + i + ".CONDATE"))));
                }
            }
            Object[] fields = {
                Text.tidy(value(row, "CompanyName")),
                value(row, "CompanyStatus"),
                value(row, "CompanyCategory"),
                day(value(row, "IncorporationDate")),
                day(value(row, "DissolutionDate")),
                encode(address),
                value(row, "RegAddress.PostCode"),
                main,
                sics.getOrDefault(main, "Unknown"),
                encode(sics),
                value(row, "Accounts.AccountCategory"),
                day(value(row, "Accounts.LastMadeUpDate")),
                day(value(row, "Accounts.NextDueDate")),
                day(value(row, "ConfStmtLastMadeUpDate")),
                day(value(row, "ConfStmtNextDueDate")),
                encode(previous)
            };
            Object[] args = new Object[21];
            args[0] = number;
            args[1] = day;
            args[2] = null;
            args[3] = file.id();
            args[4] = hash(encode(fields));
            System.arraycopy(fields, 0, args, 5, fields.length);
            batch(write, args);
            if (++pending % 1000 == 0) write.executeBatch();
        }

        @Override
        public void close() throws SQLException {
            try (write) {
                write.executeBatch();
            }
            update(
                    c,
                    db.ignore()
                            + " INTO company_profiles SELECT company_number,start_on FROM profile_work");
            update(
                    c,
                    """
                    DELETE FROM profile_work WHERE EXISTS (SELECT 1 FROM company_profile_history h
                     WHERE h.company_number=profile_work.company_number AND h.end_on IS NULL AND h.fingerprint=profile_work.fingerprint)
                    """);
            for (String field : List.of("company_name", "company_status")) {
                update(
                        c,
                        """
                        INSERT INTO identity_events(org_id,event_on,event_type,text_before,text_after,file_id)
                        SELECT m.org_id,p.start_on,?,h.%1$s,p.%1$s,p.file_id
                        FROM profile_work p JOIN company_profile_history h ON h.company_number=p.company_number AND h.end_on IS NULL
                        JOIN company_identity_matches m ON m.company_number=p.company_number AND m.end_on IS NULL
                        WHERE h.%1$s<>p.%1$s
                        """
                                .formatted(field),
                        field.equals("company_name")
                                ? "LEGAL_NAME_CHANGED"
                                : "REGISTRATION_STATUS_CHANGED");
            }
            update(
                    c,
                    """
                    DELETE FROM company_profile_history WHERE EXISTS (
                     SELECT 1 FROM profile_work p WHERE p.company_number=company_profile_history.company_number
                      AND p.start_on=company_profile_history.start_on)
                    """);
            update(
                    c,
                    """
                    UPDATE company_profile_history SET end_on=?
                    WHERE end_on IS NULL AND EXISTS (SELECT 1 FROM profile_work p WHERE p.company_number=company_profile_history.company_number)
                    """,
                    day);
            update(c, "INSERT INTO company_profile_history SELECT * FROM profile_work");
            try (var st = prepare(c, "SELECT company_number,start_on,sic_json FROM profile_work");
                    var rs = st.executeQuery();
                    var put =
                            c.prepareStatement(
                                    db.ignore() + " INTO company_sic_history VALUES (?,?,?,?)")) {
                int count = 0;
                while (rs.next()) {
                    var sics =
                            decode(
                                    rs.getString(3),
                                    new com.fasterxml.jackson.core.type.TypeReference<
                                            Map<String, String>>() {});
                    for (var sic : sics.entrySet()) {
                        batch(put, rs.getString(1), rs.getString(2), sic.getKey(), sic.getValue());
                        if (++count % 1200 == 0) put.executeBatch();
                    }
                }
                put.executeBatch();
            }
            update(c, "DROP " + (db.config.mysql ? "TEMPORARY " : "") + "TABLE profile_work");
        }
    }

    private static final class Scan {
        long rows;
        long invalid;
    }

    private static Scan scan(
            List<Input> inputs, Official.Progress progress, String stage, CompanyRow consumer)
            throws IOException, SQLException {
        Scan count = new Scan();
        for (Input input : inputs) {
            if (input.path.toString().toLowerCase(Locale.ROOT).endsWith(".csv")) {
                try (var stream = Files.newInputStream(input.path)) {
                    csv(input.file, stream, count, progress, stage, consumer);
                }
                continue;
            }
            try (var zip = new ZipFile(input.path.toFile())) {
                boolean found = false;
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    if (entry.isDirectory()
                            || !entry.getName().toLowerCase(Locale.ROOT).endsWith(".csv")) {
                        continue;
                    }
                    found = true;
                    try (var stream =
                            new CheckedInputStream(zip.getInputStream(entry), new CRC32())) {
                        csv(input.file, stream, count, progress, stage, consumer);
                        if (entry.getCrc() != stream.getChecksum().getValue()) {
                            throw new IOException("Basic data ZIP member CRC mismatch");
                        }
                    }
                }
                if (!found) throw new IOException("No company CSV found in the basic data archive");
            }
        }
        return count;
    }

    private static void csv(
            Official.FileRef file,
            InputStream input,
            Scan count,
            Official.Progress progress,
            String stage,
            CompanyRow consumer)
            throws IOException, SQLException {
        var reader =
                new BufferedReader(
                        new InputStreamReader(input, StandardCharsets.UTF_8), 256 * 1024);
        reader.mark(1);
        if (reader.read() != 0xfeff) reader.reset();
        try (var csv = CSVParser.builder().setReader(reader).setFormat(FORMAT).get()) {
            if (!csv.getHeaderMap().keySet().containsAll(REQUIRED)) {
                throw new IOException("Official basic company CSV is missing expected columns");
            }
            for (var row : csv) {
                count.rows++;
                if (!row.isConsistent()
                        || !NUMBER.matcher(
                                        value(row, "CompanyNumber").trim().toUpperCase(Locale.ROOT))
                                .matches()
                        || value(row, "CompanyName").isBlank()) {
                    count.invalid++;
                } else {
                    consumer.accept(row, file);
                }
                if (count.rows % 250_000 == 0) progress.report(stage, null, null, count.rows);
            }
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private static String value(CSVRecord row, String field) {
        if (row.isMapped(field)) {
            return row.get(field);
        }
        return "";
    }

    private static String day(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value.strip(), UK_DAY).toString();
        } catch (DateTimeException ignored) {
            try {
                return LocalDate.parse(value.strip()).toString();
            } catch (DateTimeException malformed) {
                return null;
            }
        }
    }
}
