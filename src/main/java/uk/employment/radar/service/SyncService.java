package uk.employment.radar.service;

import uk.employment.radar.model.Db;
import uk.employment.radar.source.*;

import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;

import static uk.employment.radar.model.Db.*;

public final class SyncService {
    private static final Logger LOG = Logger.getLogger(SyncService.class.getName());
    private final Db db;
    private final Official official;
    private final SponsorRegister sponsors;
    private final BasicCompanies basic;
    private final AccountsBulk accounts;

    public SyncService(Db db) {
        this.db = db;
        official = new Official(db);
        sponsors = new SponsorRegister(db, official);
        basic = new BasicCompanies(db, official);
        accounts = new AccountsBulk(db, official);
    }

    public record Result(String status, String note, Long file, Long records) {}

    @FunctionalInterface
    public interface Job {
        Result run(Official.Progress progress) throws Exception;
    }

    @FunctionalInterface
    public interface Exclusive {
        void run() throws Exception;
    }

    public boolean exclusive(Exclusive action) throws Exception {
        if (db.config.mysql) {
            try (var lock = db.open()) {
                if (number(lock, "SELECT GET_LOCK('employment_radar_ingest_v1',0)") != 1) {
                    return false;
                }
                try {
                    recoverInterrupted();
                    action.run();
                    return true;
                } finally {
                    number(lock, "SELECT RELEASE_LOCK('employment_radar_ingest_v1')");
                }
            }
        }
        Files.createDirectories(db.config.archive);
        try (var channel =
                FileChannel.open(
                        db.config.archive.resolve(".sync.lock"),
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE)) {
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException e) {
                return false;
            }
            if (lock == null) return false;
            try (lock) {
                recoverInterrupted();
                action.run();
                return true;
            }
        }
    }

    private void recoverInterrupted() throws SQLException {
        db.read(
                c ->
                        update(
                                c,
                                "UPDATE data_sync_runs"
                                        + " SET status='FAILED',finished_at=?,detail='Worker stopped before this job completed'"
                                        + " WHERE status='RUNNING'",
                                now()));
    }

    public boolean sync(String task, String slot) throws Exception {
        if (!Set.of(
                        "all",
                        "sponsor",
                        "basic",
                        "accounts",
                        "match",
                        "charts",
                        "demand",
                        "explore",
                        "maintenance",
                        "report",
                        "retry")
                .contains(task)) {
            throw new IllegalArgumentException("Unknown task");
        }
        boolean[] success = {true};
        boolean acquired =
                exclusive(
                        () -> {
                            official.register();
                            switch (task) {
                                case "all", "retry" -> {
                                    success[0] =
                                            stage(
                                                    "accounts",
                                                    slot,
                                                    progress ->
                                                            archiveAccounts("accounts", progress));
                                    success[0] =
                                            stage(
                                                            "monthly",
                                                            slot,
                                                            progress ->
                                                                    archiveAccounts(
                                                                            "monthly", progress))
                                                    && success[0];
                                    success[0] =
                                            stage("basic", slot, this::archiveBasic) && success[0];
                                    success[0] =
                                            stage("sponsor", slot, this::syncSponsor) && success[0];
                                    success[0] = stage("match", slot, this::match) && success[0];
                                    success[0] =
                                            stage("accounts_parse", slot, this::parseAccounts)
                                                    && success[0];
                                    success[0] =
                                            stage("charts", slot, progress -> updateCharts())
                                                    && success[0];
                                    success[0] = collectDemand(slot) && success[0];
                                    success[0] = maintain(slot) && success[0];
                                    success[0] =
                                            stage("report", slot, progress -> updateReport())
                                                    && success[0];
                                }
                                case "accounts" -> {
                                    success[0] =
                                            stage(
                                                    "accounts",
                                                    slot,
                                                    progress ->
                                                            archiveAccounts("accounts", progress));
                                    success[0] =
                                            stage(
                                                            "monthly",
                                                            slot,
                                                            progress ->
                                                                    archiveAccounts(
                                                                            "monthly", progress))
                                                    && success[0];
                                    success[0] =
                                            stage("accounts_parse", slot, this::parseAccounts)
                                                    && success[0];
                                }
                                case "basic" ->
                                        success[0] = stage("basic", slot, this::archiveBasic);
                                case "sponsor" ->
                                        success[0] = stage("sponsor", slot, this::syncSponsor);
                                case "match" -> {
                                    success[0] = stage("match", slot, this::match);
                                    success[0] =
                                            stage("accounts_parse", slot, this::parseAccounts)
                                                    && success[0];
                                }
                                case "charts" ->
                                        success[0] =
                                                stage("charts", slot, progress -> updateCharts());
                                case "demand" -> success[0] = collectDemand(slot);
                                case "explore" -> success[0] = explore(slot);
                                case "maintenance" -> success[0] = maintain(slot);
                                case "report" ->
                                        success[0] =
                                                stage("report", slot, progress -> updateReport());
                                default -> throw new IllegalStateException();
                            }
                            if (Set.of("all", "retry", "accounts", "sponsor", "match")
                                    .contains(task)) {
                                success[0] =
                                        stage(
                                                        "retention",
                                                        slot,
                                                        p -> {
                                                            int removed = official.retainLatest();
                                                            return new Result(
                                                                    removed > 0
                                                                            ? "UPDATED"
                                                                            : "NO_DATA_CHANGE",
                                                                    "Kept the latest validated release per source. Retired "
                                                                            + removed
                                                                            + " raw attachment(s). Database history retained.",
                                                                    null,
                                                                    (long) removed);
                                                        })
                                                && success[0];
                            }
                        });
        return acquired && success[0];
    }

    private boolean explore(String slot) throws SQLException {
        var hiring = new Hiring(db);
        boolean success = stage("discovery", slot, hiring::scan);
        var collector = new DemandCollector(db);
        var newBoardIds = hiring.newBoards();
        if (!newBoardIds.isEmpty()) {
            for (var board : hiring.active()) {
                if (newBoardIds.contains(board.id())) {
                    success = stage(board.id(), slot, p -> hiring.updateJobs(board, collector))
                            && success;
                }
            }
        }
        return success;
    }

    private boolean collectDemand(String slot) throws SQLException {
        var collector = new DemandCollector(db);
        boolean success = stage("fts", slot, p -> collector.collect("fts", p));
        var hiring = new Hiring(db);
        // Run each stage even if an earlier source failed.
        success = stage("discovery", slot, hiring::discover) && success;
        for (var board : hiring.active()) {
            success = stage(board.id(), slot, p -> hiring.updateJobs(board, collector)) && success;
        }
        return success;
    }

    private boolean maintain(String slot) throws SQLException {
        var maintenance = new StorageMonitor(db);
        boolean cleaned = stage("cleanup", slot, p -> maintenance.cleanup(db.config.today()));
        return stage("storage", slot, p -> maintenance.measure(db.config.today())) && cleaned;
    }

    public boolean stage(String source, String slot, Job action) throws SQLException {
        long run =
                db.read(
                        c ->
                                insert(
                                        c,
                                        "INSERT INTO data_sync_runs(source_id,slot,started_at,status,stage)"
                                                + " VALUES (?,?,?,'RUNNING','starting')",
                                        source,
                                        slot,
                                        now()));
        try {
            Result result =
                    action.run(
                            (phase, bytes, total, records) ->
                                    db.read(
                                            c ->
                                                    update(
                                                            c,
                                                            """
                    UPDATE data_sync_runs SET stage=?,bytes_done=COALESCE(?,bytes_done),bytes_total=COALESCE(?,bytes_total),
                    records_count=COALESCE(?,records_count) WHERE id=?
                    """,
                                                            phase,
                                                            bytes,
                                                            total,
                                                            records,
                                                            run)));
            db.read(
                    c ->
                            update(
                                    c,
                                    """
                    UPDATE data_sync_runs SET finished_at=?,status=?,stage='complete',detail=?,file_id=?,
                    records_count=COALESCE(?,records_count) WHERE id=?
                    """,
                                    now(),
                                    result.status,
                                    shorten(result.note, 740),
                                    result.file,
                                    result.records,
                                    run));
            LOG.info(() -> source + " " + result.status + " · " + result.note);
            return !result.status.equals("FAILED");
        } catch (Exception error) {
            String note = shorten(message(error), 740);
            db.read(
                    c ->
                            update(
                                    c,
                                    "UPDATE data_sync_runs SET finished_at=?,status='FAILED',detail=? WHERE id=?",
                                    now(),
                                    note,
                                    run));
            LOG.log(Level.WARNING, source + " FAILED · " + note);
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }

    private Result syncSponsor(Official.Progress progress) throws Exception {
        var link = official.discover("sponsor").getFirst();
        var file = official.archive(link, progress);
        if (file.status().equals("PROCESSED") || file.status().equals("ROLLED_BACK")) {
            return result(
                    "NO_NEW_VERSION", "Latest official attachment is already recorded", file, null);
        }
        if (file.status().equals("REJECTED")) {
            throw new IOException("Latest official attachment remains quarantined");
        }
        try {
            var result = sponsors.importFile(file, progress);
            return result(
                    result.changed() ? "UPDATED" : "NO_DATA_CHANGE",
                    result.detail(),
                    file,
                    result.rows());
        } catch (IOException | IllegalArgumentException invalid) {
            db.read(
                    c ->
                            update(
                                    c,
                                    "UPDATE source_files SET status='REJECTED',detail=? WHERE id=?",
                                    shorten(message(invalid), 700),
                                    file.id()));
            throw invalid;
        }
    }

    private Result archiveBasic(Official.Progress progress) throws Exception {
        var links = official.discover("basic");
        var files = archiveLinks(links, progress);
        var first = files.getFirst();
        if (files.stream().anyMatch(file -> file.status().equals("ROLLED_BACK"))) {
            return result("NO_NEW_VERSION", "Latest company release was rolled back", first, null);
        }
        boolean newFiles = files.stream().anyMatch(file -> file.status().equals("ARCHIVED"));
        return result(
                newFiles ? "UPDATED" : "NO_NEW_VERSION",
                newFiles
                        ? "Official company snapshot archived for matching"
                        : "Latest official company snapshot is already recorded",
                first,
                null);
    }

    private Result archiveAccounts(String source, Official.Progress progress) throws Exception {
        var links = official.discover(source);
        if (links.isEmpty()) {
            return result(
                    "NO_NEW_VERSION",
                    "Publisher currently lists no monthly attachment",
                    null,
                    null);
        }
        Set<String> known =
                db.read(
                        c -> {
                            Set<String> versions = new HashSet<>();
                            for (var row :
                                    rows(
                                            c,
                                            "SELECT version_key FROM source_files WHERE source_id=?",
                                            source)) {
                                versions.add(str(row, "version_key"));
                            }
                            return versions;
                        });
        var files = archiveLinks(links, progress);
        if (source.equals("accounts")) recordGaps(files);
        var updated = files.stream().filter(f -> !known.contains(f.version())).count();
        return result(
                updated > 0 ? "UPDATED" : "NO_NEW_VERSION",
                updated + " new file(s); checked " + files.size() + " available attachment(s)",
                files.getLast(),
                null);
    }

    private List<Official.FileRef> archiveLinks(
            List<Official.Link> links, Official.Progress progress) throws Exception {
        List<Official.FileRef> refs = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        for (var link : links) {
            try {
                refs.add(official.archive(link, progress));
            } catch (IOException e) {
                failures.add(link.version() + " · " + message(e));
            }
        }
        if (!failures.isEmpty()) throw new IOException(String.join(" | ", failures));
        return refs;
    }

    private void recordGaps(List<Official.FileRef> current) throws SQLException {
        if (current.isEmpty()) return;
        Set<String> observed =
                db.read(
                        c -> {
                            var dates = new TreeSet<String>();
                            for (var row :
                                    rows(
                                            c,
                                            "SELECT DISTINCT published_on FROM source_files"
                                                    + " WHERE source_id='accounts'"
                                                    + " AND status<>'ROLLED_BACK'")) {
                                dates.add(str(row, "published_on"));
                            }
                            return dates;
                        });
        if (observed.isEmpty()) return;
        LocalDate start = LocalDate.parse(observed.iterator().next());
        LocalDate end = LocalDate.parse(current.getLast().day());
        List<String> gaps = new ArrayList<>();
        for (var date = start; !date.isAfter(end); date = date.plusDays(1)) {
            if (!Set.of(DayOfWeek.SUNDAY, DayOfWeek.MONDAY).contains(date.getDayOfWeek())
                    && !observed.contains(date.toString())) {
                gaps.add(date.toString());
            }
        }
        db.transaction(
                c -> {
                    update(c, "DELETE FROM system_settings WHERE setting_key='accounts.gaps'");
                    update(
                            c,
                            "INSERT INTO system_settings VALUES ('accounts.gaps',?,?)",
                            encode(gaps.stream().skip(Math.max(0, gaps.size() - 55)).toList()),
                            now());
                    return null;
                });
    }

    private Result match(Official.Progress progress) throws Exception {
        var files =
                db.read(
                        c ->
                                rows(
                                                c,
                                                """
                SELECT * FROM source_files WHERE source_id='basic' AND archive_path<>'' AND status IN ('ARCHIVED','PROCESSED')
                AND published_on=(SELECT MAX(published_on) FROM source_files WHERE source_id='basic' AND status IN ('ARCHIVED','PROCESSED'))
                ORDER BY version_key
                """)
                                        .stream()
                                        .map(Official::ref)
                                        .toList());
        if (files.isEmpty()) {
            return result("NO_NEW_VERSION", "Awaiting a verified company snapshot", null, null);
        }
        // Refuse to process a partial split release even if its successfully downloaded parts are
        // in the archive.
        var parts = java.util.regex.Pattern.compile("-part(\\d+)_(\\d+)");
        var part = parts.matcher(files.getFirst().version());
        if (part.find() && files.size() != Integer.parseInt(part.group(2))) {
            throw new IOException("Company snapshot archive is incomplete");
        }
        var result = basic.match(files, progress);
        return result(
                result.changed() ? "UPDATED" : "NO_DATA_CHANGE",
                result.changed()
                        ? "Inspected "
                                + result.inspected()
                                + " records · "
                                + result.matched()
                                + " accepted matches · "
                                + result.review()
                                + " candidates or conflicts · "
                                + result.targets()
                                + " examined · "
                                + result.malformed()
                                + " malformed CSV records"
                        : "Matching is current or awaiting its sponsor baseline",
                files.getFirst(),
                result.inspected());
    }

    private Result parseAccounts(Official.Progress progress) throws Exception {
        var targets = accounts.targets();
        if (targets.numbers().isEmpty()) {
            return result(
                    "NO_DATA_CHANGE",
                    "Accounts archived. Identity matching is required before parsing.",
                    null,
                    null);
        }
        var files =
                db.read(
                        c ->
                                rows(
                                                c,
                                                """
                SELECT * FROM source_files WHERE source_id IN ('accounts','monthly') AND archive_path<>'' AND status IN ('ARCHIVED','PROCESSED')
                ORDER BY CASE WHEN source_id='accounts' THEN 0 ELSE 1 END,published_on DESC,id DESC
                """)
                                        .stream()
                                        .map(Official::ref)
                                        .toList());
        long reports = 0, filesChecked = 0, observations = 0;
        Official.FileRef last = null;
        List<String> failures = new ArrayList<>();
        for (var file : files) {
            if (accounts.needs(file, targets)) {
                try {
                    var scan = accounts.scan(file, targets, progress);
                    reports += scan.newReports();
                    observations += scan.selected();
                    filesChecked++;
                    last = file;
                } catch (IOException | IllegalArgumentException invalid) {
                    String note = shorten(message(invalid), 525);
                    db.read(
                            c ->
                                    update(
                                            c,
                                            "UPDATE source_files SET detail=? WHERE id=?",
                                            note,
                                            file.id()));
                    failures.add(file.version() + ": " + note);
                }
            }
        }
        if (!failures.isEmpty()) {
            return result("FAILED", String.join(" | ", failures), last, observations);
        }
        return result(
                reports > 0 ? "UPDATED" : "NO_DATA_CHANGE",
                filesChecked + " files scanned · " + reports + " new financial observations",
                last,
                observations);
    }

    private Result updateCharts() throws SQLException {
        return new DailyJobs(db).calculate(db.config.today());
    }

    private Result updateReport() throws SQLException {
        return new DailyJobs(db).publish(db.config.today());
    }

    public void rollbackSponsor() throws Exception {
        if (!exclusive(
                () ->
                        db.transaction(
                                c -> {
                                    var row =
                                            one(
                                                    c,
                                                    "SELECT * FROM sponsor_snapshots"
                                                            + " WHERE valid=1"
                                                            + " ORDER BY published_on DESC,file_id DESC"
                                                            + " LIMIT 1");
                                    if (row == null || id(row, "first_snapshot") == 1) {
                                        throw new IllegalArgumentException(
                                                "A previous validated sponsor snapshot is required");
                                    }
                                    String day = str(row, "published_on");
                                    long file = id(row, "file_id");
                                    for (String table :
                                            List.of("sponsor_records", "sponsor_roster")) {
                                        update(
                                                c,
                                                "DELETE FROM " + table + " WHERE start_on=?",
                                                day);
                                        update(
                                                c,
                                                "UPDATE "
                                                        + table
                                                        + " SET end_on=NULL WHERE end_on=?",
                                                day);
                                    }
                                    update(
                                            c,
                                            "UPDATE sponsor_snapshots SET valid=0 WHERE file_id=?",
                                            file);
                                    update(
                                            c,
                                            "UPDATE source_files"
                                                    + " SET status='ROLLED_BACK',detail='Operator rolled back this validated sponsor snapshot'"
                                                    + " WHERE id=?",
                                            file);
                                    insert(
                                            c,
                                            "INSERT INTO data_sync_runs(source_id,started_at,finished_at,status,stage,detail,file_id)"
                                                    + " VALUES ('sponsor',?,?,'ROLLED_BACK','complete',?,?)",
                                            now(),
                                            now(),
                                            "Previous valid register restored. Source and event archive retained.",
                                            file);
                                    update(
                                            c,
                                            "DELETE FROM system_settings WHERE setting_key='market.index'");
                                    for (String table :
                                            List.of(
                                                    "employer_score_history",
                                                    "employer_scores",
                                                    "industry_metrics",
                                                    "geographic_metrics",
                                                    "industry_locations",
                                                    "wage_distributions")) {
                                        update(
                                                c,
                                                "DELETE FROM "
                                                        + table
                                                        + " WHERE observed_on IN (SELECT observed_on FROM daily_market_metrics WHERE snapshot_file_id=?)",
                                                file);
                                    }
                                    update(
                                            c,
                                            "DELETE FROM data_quality_metrics WHERE measured_on"
                                                    + " IN (SELECT observed_on FROM daily_market_metrics"
                                                    + " WHERE snapshot_file_id=?)",
                                            file);
                                    update(c, "DELETE FROM risk_events WHERE opened_on>=?", day);
                                    update(
                                            c,
                                            "UPDATE risk_events SET closed_on=NULL WHERE closed_on>=?",
                                            day);
                                    update(
                                            c,
                                            "DELETE FROM daily_market_metrics WHERE snapshot_file_id=?",
                                            file);
                                    return null;
                                }))) {
            throw new IllegalStateException("A sync is running");
        }
    }

    private static Result result(String state, String note, Official.FileRef file, Long records) {
        return new Result(state, note, file == null ? null : file.id(), records);
    }

    public static String message(Throwable e) {
        String text = e.getMessage();
        if (text == null) {
            return e.getClass().getSimpleName();
        }
        return text;
    }

    static String shorten(String text, int size) {
        if (text.length() > size) {
            return text.substring(0, size);
        }
        return text;
    }
}
