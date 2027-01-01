package uk.employment.radar.service;

import uk.employment.radar.model.Db;

import java.io.IOException;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.logging.Logger;

import static uk.employment.radar.model.Db.*;

/**
 * Runs under the worker's existing write lock. Never touches other applications or recovery files.
 */
public final class StorageMonitor {
    private static final Logger LOG = Logger.getLogger(StorageMonitor.class.getName());
    private static final long GIB = 1L << 30;
    private final Db db;

    public StorageMonitor(Db db) {
        this.db = db;
    }

    public SyncService.Result cleanup(LocalDate day) throws SQLException, IOException {
        int detailDays = db.config.integer("demand.detail.days", 90);
        int summaryDays = db.config.integer("demand.summary.days", 365);
        if (detailDays < 1 || summaryDays < detailDays || summaryDays > 3650) {
            throw new IllegalArgumentException("Invalid demand retention");
        }
        String today = day.toString();
        int parts = 0;
        String week = day.minusDays(7).toString();
        var prior =
                db.read(
                        c ->
                                one(
                                        c,
                                        "SELECT updated_at FROM system_settings WHERE"
                                            + " setting_key='cleanup.weekly'"));
        boolean weekly =
                prior == null || str(prior, "updated_at").substring(0, 10).compareTo(week) <= 0;
        if (weekly) parts = purgeTemporary(day);
        int removed = parts;
        var actions =
                db.transaction(
                        c -> {
                            int expired =
                                    update(
                                            c,
                                            "UPDATE employer_demands SET"
                                                + " closed_on=?,close_reason='EXPIRED' WHERE"
                                                + " closed_on IS NULL AND deadline IS NOT NULL AND"
                                                + " deadline<=?",
                                            today,
                                            now());
                            // Preserve the previous month's counts before any underlying rows can
                            // be retired.
                            var current = YearMonth.from(day);
                            String marker = "demand.aggregated";
                            var processed =
                                    one(
                                            c,
                                            "SELECT setting_value FROM system_settings WHERE"
                                                + " setting_key=?",
                                            marker);
                            YearMonth month =
                                    processed == null
                                            ? current.minusMonths(1)
                                            : YearMonth.parse(str(processed, "setting_value"))
                                                    .plusMonths(1);
                            if (processed == null) {
                                var earliest =
                                        one(
                                                c,
                                                "SELECT MIN(observed_on) AS first_day FROM"
                                                    + " employer_demands");
                                if (earliest.get("first_day") != null) {
                                    month =
                                            YearMonth.from(
                                                    LocalDate.parse(str(earliest, "first_day")));
                                }
                            }
                            for (; month.isBefore(current); month = month.plusMonths(1)) {
                                String start = month.atDay(1).toString(),
                                        end = month.plusMonths(1).atDay(1).toString();
                                update(
                                        c,
                                        "DELETE FROM demand_monthly WHERE month_key=?",
                                        month.toString());
                                update(
                                        c,
                                        """
                        INSERT INTO demand_monthly(month_key,kind,sector,additions,revisions,withdrawals)
                        SELECT ?,kind,sector,
                        COUNT(CASE WHEN observed_on>=? AND observed_on<? AND event_kind='NEW' THEN 1 END),
                        COUNT(CASE WHEN observed_on>=? AND observed_on<? AND event_kind='CHANGED' THEN 1 END),
                        COUNT(CASE WHEN closed_on>=? AND closed_on<? AND close_reason<>'REVISED' THEN 1 END)
                        FROM employer_demands WHERE (observed_on>=? AND observed_on<?) OR (closed_on>=? AND closed_on<?)
                        GROUP BY kind,sector
                        """,
                                        month.toString(),
                                        start,
                                        end,
                                        start,
                                        end,
                                        start,
                                        end,
                                        start,
                                        end,
                                        start,
                                        end);
                                update(
                                        c,
                                        "DELETE FROM system_settings WHERE setting_key=?",
                                        marker);
                                update(
                                        c,
                                        "INSERT INTO system_settings VALUES (?,?,?)",
                                        marker,
                                        month.toString(),
                                        now());
                            }
                            int compact =
                                    update(
                                            c,
                                            "UPDATE employer_demands SET evidence=NULL,"
                                                + " fingerprint='' WHERE closed_on<=? AND evidence"
                                                + " IS NOT NULL",
                                            day.minusDays(detailDays).toString());
                            int purged =
                                    update(
                                            c,
                                            "DELETE FROM employer_demands WHERE closed_on<=?",
                                            day.minusDays(summaryDays).toString());
                            int cache = 0;
                            if (weekly) {
                                cache =
                                        update(
                                                c,
                                                "DELETE FROM api_cache WHERE stored_at<?",
                                                week + "T00:00:00Z");
                                update(
                                        c,
                                        "DELETE FROM system_settings WHERE"
                                            + " setting_key='cleanup.weekly'");
                                update(
                                        c,
                                        "INSERT INTO system_settings VALUES"
                                            + " ('cleanup.weekly','done',?)",
                                        today + "T00:00:00Z");
                            }
                            // Retain the audit trail, errors, source references and user actions.
                            // Drop verbose transient progress only.
                            int logs =
                                    update(
                                            c,
                                            """
                        UPDATE data_sync_runs SET detail=NULL,bytes_done=NULL,bytes_total=NULL
                        WHERE finished_at<? AND status IN ('NO_NEW_VERSION','NO_DATA_CHANGE','UPDATED')
                        AND file_id IS NULL AND (detail IS NOT NULL OR bytes_done IS NOT NULL OR bytes_total IS NOT NULL)
                        AND source_id NOT IN ('retention','cleanup','storage','fts','discovery') AND source_id NOT IN (SELECT source_id FROM hiring_boards)
                        """,
                                            day.minusDays(30) + "T00:00:00Z");
                            return object(
                                    "expired",
                                    expired,
                                    "compacted",
                                    compact,
                                    "purged",
                                    purged,
                                    "cache",
                                    cache,
                                    "temp",
                                    removed,
                                    "logs",
                                    logs);
                        });
        long affected = actions.values().stream().mapToLong(n -> ((Number) n).longValue()).sum();
        return new SyncService.Result(
                affected > 0 ? "UPDATED" : "NO_DATA_CHANGE", encode(actions), null, affected);
    }

    private int purgeTemporary(LocalDate day) throws IOException {
        Path dir = db.config.archive.resolve(".partial");
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(db.config.archive)) {
            return 0;
        }
        Instant cutoff = day.minusDays(7).atStartOfDay(db.config.zone).toInstant();
        int n = 0;
        try (var files = Files.newDirectoryStream(dir)) {
            for (Path file : files) {
                if (!file.getFileName().toString().matches("[a-f0-9]{64}\\.(part|receipt|http|log)")
                        || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                if (Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS)
                                .toInstant()
                                .isBefore(cutoff)
                        && Files.deleteIfExists(file)) {
                    n++;
                }
            }
        }
        return n;
    }

    public SyncService.Result measure(LocalDate day) throws IOException, SQLException {
        Files.createDirectories(db.config.archive);
        long free = Files.getFileStore(db.config.archive).getUsableSpace();
        long reserve = GIB * Math.max(0, db.config.integer("archive.reserve.gib", 4));
        long warning = Math.max(reserve + GIB, GIB * db.config.integer("storage.warning.gib", 10));
        String level = free <= reserve ? "CRITICAL" : free <= warning ? "WARNING" : "OK";
        var value =
                db.transaction(
                        c -> {
                            long data, index;
                            if (db.config.mysql) {
                                var row =
                                        one(
                                                c,
                                                "SELECT SUM(DATA_LENGTH) AS"
                                                    + " bytes_used,SUM(INDEX_LENGTH) AS bytes_idx"
                                                    + " FROM information_schema.tables WHERE"
                                                    + " TABLE_SCHEMA=DATABASE()");
                                data = id(row, "bytes_used");
                                index = id(row, "bytes_idx");
                            } else {
                                data =
                                        number(c, "PRAGMA page_count")
                                                * number(c, "PRAGMA page_size");
                                index = 0; // SQLite allocation already includes indexes.
                            }
                            long archive =
                                    number(
                                            c,
                                            "SELECT COALESCE(SUM(file_bytes),0) FROM source_files"
                                                + " WHERE archive_path<>''");
                            var action =
                                    one(
                                            c,
                                            "SELECT status,detail FROM data_sync_runs WHERE"
                                                + " source_id='cleanup' ORDER BY id DESC LIMIT 1");
                            String actions =
                                    action != null && !"FAILED".equals(action.get("status"))
                                            ? str(action, "detail")
                                            : "{}";
                            update(
                                    c,
                                    "DELETE FROM storage_daily WHERE observed_on=?",
                                    day.toString());
                            update(
                                    c,
                                    "INSERT INTO storage_daily VALUES (?,?,?,?,?,?,?,?,?,?)",
                                    day.toString(),
                                    now(),
                                    data,
                                    index,
                                    archive,
                                    free,
                                    reserve,
                                    warning,
                                    level,
                                    actions);
                            return summary(c, day.toString());
                        });
        if (!level.equals("OK") || Boolean.TRUE.equals(value.get("forecastWarning"))) {
            LOG.warning(
                    "Storage capacity alert: "
                            + level
                            + "; reserve "
                            + reserve
                            + " bytes, free "
                            + free);
        }
        return new SyncService.Result("UPDATED", "Daily storage measurement: " + level, null, null);
    }

    public static Map<String, Object> summary(Connection c, String day) throws SQLException {
        var current =
                one(
                        c,
                        "SELECT * FROM storage_daily WHERE observed_on<=? ORDER BY observed_on DESC"
                            + " LIMIT 1",
                        day);
        if (current == null) return null;
        var end = LocalDate.parse(str(current, "observed_on"));
        long databaseBytes = id(current, "data_bytes") + id(current, "index_bytes");
        current.put("databaseBytes", databaseBytes);
        for (int days : List.of(1, 7, 30)) {
            var prior =
                    one(
                            c,
                            "SELECT data_bytes,index_bytes,free_bytes FROM storage_daily WHERE"
                                + " observed_on=?",
                            end.minusDays(days).toString());
            current.put(
                    "growth" + days,
                    prior == null
                            ? null
                            : databaseBytes - id(prior, "data_bytes") - id(prior, "index_bytes"));
            if (days == 7 && prior != null) {
                long freeBytes = id(current, "free_bytes");
                double dailyLossBytes = (id(prior, "free_bytes") - freeBytes) / 7.0;
                if (dailyLossBytes > 0) {
                    long daysToReserve =
                            Math.max(
                                    0,
                                    (long)
                                            Math.floor(
                                                    (freeBytes - id(current, "reserve_bytes"))
                                                            / dailyLossBytes));
                    current.put("daysToReserve", daysToReserve);
                    current.put("forecastWarning", daysToReserve <= 30);
                }
            }
        }
        return current;
    }

    public static Map<String, Object> history(Connection c, LocalDate day) throws SQLException {
        return object(
                "current",
                summary(c, day.toString()),
                "samples",
                rows(
                        c,
                        """
                        SELECT observed_on,data_bytes+index_bytes AS db_bytes,archive_bytes,free_bytes
                        FROM storage_daily WHERE observed_on>=? ORDER BY observed_on
                        """,
                        day.minusDays(89).toString()));
    }
}
