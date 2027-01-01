package uk.employment.radar.service;

import com.fasterxml.jackson.core.type.TypeReference;
import uk.employment.radar.model.Db;
import uk.employment.radar.model.Text;
import uk.employment.radar.source.DemandFeeds.Entry;
import uk.employment.radar.source.DemandFeeds;
import uk.employment.radar.source.Official;

import java.io.IOException;
import java.sql.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static uk.employment.radar.model.Db.*;

/**
 * One logical item per feed and reference. Reports point to immutable revisions, not copied text.
 */
public final class DemandCollector {
    private final Db db;
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    public DemandCollector(Db db) {
        this.db = db;
    }

    public SyncService.Result collect(String source, Official.Progress progress) throws Exception {
        Instant until = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        var watermark =
                db.read(
                        c ->
                                one(
                                        c,
                                        "SELECT setting_value FROM system_settings WHERE"
                                                + " setting_key='demand.fts.through'"));
        Instant from =
                watermark == null
                        ? until.minus(Duration.ofDays(5))
                        : Instant.parse(str(watermark, "setting_value")).minus(Duration.ofHours(2));
        if (from.isAfter(until)) throw new IOException("Feed clock moved backwards");
        // Fetch all pages before taking the database transaction. Catch up in bounded windows.
        Instant end =
                source.equals("fts") && from.plus(Duration.ofDays(5)).isBefore(until)
                        ? from.plus(Duration.ofDays(5))
                        : until;
        var entries = DemandFeeds.fetch(source, from, end, DemandFeeds::download);
        progress.report("matching", null, null, (long) entries.size());
        var result = apply(source, entries, until, end);
        if (end.isBefore(until)) {
            return new SyncService.Result(
                    "FAILED",
                    "Partial catch-up through " + end + "; retry to reach the latest notices",
                    null,
                    result.records());
        }
        return result;
    }

    private static Long match(Connection c, Entry item) throws SQLException {
        // Organisation links identify the related register record.
        String field = item.number().isBlank() ? "search_name" : "company_number";
        String value = item.number().isBlank() ? Text.norm(item.name()) : item.number();
        if (value.isBlank()) return null;
        var results = rows(c, "SELECT id FROM market_index WHERE " + field + "=? LIMIT 2", value);
        return results.size() == 1 ? id(results.getFirst(), "id") : null;
    }

    public SyncService.Result apply(
            String source, List<Entry> entries, Instant now, Instant through) throws SQLException {
        return apply(source, entries, now, through, null);
    }

    public SyncService.Result apply(
            String source, List<Entry> entries, Instant now, Instant through, String digest)
            throws SQLException {
        String day = now.atZone(db.config.zone).toLocalDate().toString();
        boolean jobs = !source.equals("fts");
        if (jobs && entries.isEmpty()) throw new IllegalArgumentException("No confirmed board");
        return db.transaction(
                c -> {
                    Map<String, Map<String, Object>> open = new HashMap<>();
                    for (var row :
                            rows(
                                    c,
                                    "SELECT"
                                        + " id,reference_key,first_seen,last_seen,published_at,fingerprint"
                                        + " FROM employer_demands WHERE source_id=? AND closed_on"
                                        + " IS NULL",
                                    source)) {
                        open.put(str(row, "reference_key"), row);
                    }
                    if (jobs && open.size() >= 10 && entries.size() * 4 < open.size()) {
                        // A truncated but parseable response must not cause bulk withdrawals.
                        throw new IllegalArgumentException(
                                "Exceptional board contraction. Confirm coverage before retiring"
                                        + " jobs.");
                    }
                    int added = 0, changed = 0, closed = 0;
                    Set<String> seen = new HashSet<>();
                    for (var item : entries) {
                        if (!seen.add(item.reference())) {
                            throw new IllegalArgumentException("Duplicate feed reference");
                        }
                        var old = open.remove(item.reference());
                        if (old != null && item.published().compareTo(str(old, "published_at")) < 0) {
                            continue;
                        }
                        String reason = item.reason();
                        if (item.deadline() != null && !Instant.parse(item.deadline()).isAfter(now)) {
                            reason = "EXPIRED";
                        }
                        if (reason != null) {
                            if (old != null) closed += close(c, old, day, reason);
                            continue;
                        }
                        var evidence = item.details();
                        String payload = encode(evidence);
                        String signature =
                                hash(
                                        encode(
                                                List.of(
                                                        item.name(),
                                                        item.title(),
                                                        item.link(),
                                                        item.published(),
                                                        Objects.toString(item.deadline(), ""),
                                                        payload)));
                        if (old != null && signature.equals(old.get("fingerprint"))) {
                            update(
                                    c,
                                    "UPDATE employer_demands SET last_seen=? WHERE id=?",
                                    day,
                                    old.get("id"));
                            continue;
                        }
                        if (old != null) {
                            close(c, old, day, "REVISED");
                            changed++;
                        } else {
                            added++;
                        }
                        update(
                                c,
                                """
                        INSERT INTO employer_demands(source_id,reference_key,org_id,organisation,kind,sector,tag,title,
                            source_url,published_at,deadline,first_seen,observed_on,last_seen,fingerprint,evidence,event_kind)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """,
                                source,
                                item.reference(),
                                match(c, item),
                                item.name(),
                                jobs ? "HIRING" : "PROCUREMENT",
                                evidence.get("sector"),
                                evidence.get("topic"),
                                item.title(),
                                item.link(),
                                item.published(),
                                item.deadline(),
                                old == null ? day : old.get("first_seen"),
                                day,
                                day,
                                signature,
                                payload,
                                old == null ? "NEW" : "CHANGED");
                    }
                    if (jobs) {
                        if (digest != null) {
                            String marker = "jobs.digest." + source;
                            update(c, "DELETE FROM system_settings WHERE setting_key=?", marker);
                            update(
                                    c,
                                    "INSERT INTO system_settings VALUES (?,?,?)",
                                    marker,
                                    digest,
                                    now.toString());
                        }
                        // Only a successfully parsed, complete board can withdraw missing items.
                        for (var stale : open.values()) closed += close(c, stale, day, "REMOVED");
                    } else {
                        update(
                                c,
                                "DELETE FROM system_settings WHERE"
                                        + " setting_key='demand.fts.through'");
                        update(
                                c,
                                "INSERT INTO system_settings VALUES ('demand.fts.through',?,?)",
                                through.toString(),
                                now.toString());
                    }
                    return new SyncService.Result(
                            added + changed + closed > 0 ? "UPDATED" : "NO_DATA_CHANGE",
                            added + " new, " + changed + " revised, " + closed + " closed",
                            null,
                            (long) entries.size());
                });
    }

    private static int close(Connection c, Map<String, Object> row, String day, String why)
            throws SQLException {
        return update(
                c,
                "UPDATE employer_demands SET closed_on=?,close_reason=? WHERE id=? AND closed_on IS"
                        + " NULL",
                day,
                why,
                row.get("id"));
    }

    private static List<Map<String, Object>> checks(Connection c, String day) throws SQLException {
        return rows(
                c,
                """
                SELECT source_id,status,finished_at, (SELECT employer FROM hiring_boards b WHERE b.source_id=r.source_id) AS employer FROM data_sync_runs r
                WHERE id IN (SELECT MAX(id) FROM data_sync_runs WHERE (source_id='fts' OR source_id IN (SELECT b.source_id FROM hiring_boards b JOIN market_index m ON m.id=b.org_id AND m.company_number=b.company_number))
                AND started_at<? GROUP BY source_id) ORDER BY source_id
                """,
                LocalDate.parse(day)
                        .plusDays(1)
                        .atStartOfDay(ZoneId.of("Europe/London"))
                        .toInstant()
                        .toString());
    }

    public static Map<String, Object> snapshot(Connection c, String day) throws SQLException {
        var sources = checks(c, day);
        var fresh = new ArrayList<String>();
        for (var s : sources) {
            String at = str(s, "finished_at");
            if (at != null
                    && Instant.parse(at)
                            .atZone(ZoneId.of("Europe/London"))
                            .toLocalDate()
                            .toString()
                            .equals(day)
                    && Set.of("UPDATED", "NO_DATA_CHANGE").contains(str(s, "status"))) {
                fresh.add(str(s, "source_id"));
            }
        }
        var picks = new ArrayList<Long>();
        long count = 0, added = 0, changed = 0;
        String cutoff = now();
        if (!fresh.isEmpty()) {
            String clause =
                    " FROM employer_demands WHERE closed_on IS NULL AND observed_on<=? AND"
                            + " (deadline IS NULL OR deadline>?) AND source_id IN ("
                            + marks(fresh.size())
                            + ")";
            var args = new ArrayList<Object>(List.of(day, cutoff));
            args.addAll(fresh);
            for (var group :
                    rows(
                            c,
                            "SELECT observed_on,event_kind,COUNT(*) AS n"
                                    + clause
                                    + " GROUP BY observed_on,event_kind",
                            args.toArray())) {
                long n = id(group, "n");
                count += n;
                if (day.equals(group.get("observed_on"))) {
                    if ("NEW".equals(group.get("event_kind"))) {
                        added += n;
                    } else {
                        changed += n;
                    }
                }
            }
            for (String kind : List.of("PROCUREMENT", "HIRING")) {
                var params = new ArrayList<>(args);
                params.add(kind);
                var items =
                        rows(
                                c,
                                "SELECT id FROM (SELECT id,observed_on,published_at,org_id,"
                                        + " ROW_NUMBER() OVER (PARTITION BY organisation ORDER BY"
                                        + " observed_on DESC,published_at DESC,id DESC) AS pos"
                                        + clause
                                        + " AND kind=?) chosen ORDER BY pos,observed_on DESC, CASE"
                                        + " WHEN org_id IS NULL THEN 1 ELSE 0 END, published_at"
                                        + " DESC,id DESC LIMIT 12",
                                params.toArray());
                items.forEach(row -> picks.add(id(row, "id")));
            }
        }
        return object(
                "count",
                count,
                "added",
                added,
                "changed",
                changed,
                "ids",
                picks,
                "sources",
                sources.stream()
                        .filter(
                                x ->
                                        !fresh.contains(str(x, "source_id"))
                                                || "fts".equals(x.get("source_id")))
                        .limit(20)
                        .toList(),
                "checked",
                fresh.size(),
                "expected",
                1
                        + number(
                                c,
                                "SELECT COUNT(*) FROM hiring_boards b JOIN market_index m ON"
                                        + " b.org_id=m.id AND b.company_number=m.company_number"),
                "discovery",
                one(
                        c,
                        "SELECT COUNT(*) AS eligible,COUNT(checked_on) AS verified,COUNT(CASE WHEN"
                            + " scan_state='RETRY' THEN 1 END) AS deferred,COUNT(CASE WHEN"
                            + " scan_state='LINKED' THEN 1 END) AS linked FROM hiring_scan"),
                "boards",
                rows(
                        c,
                        "SELECT provider,COUNT(*) AS n FROM hiring_boards b JOIN market_index m ON"
                                + " b.org_id=m.id AND b.company_number=m.company_number GROUP BY"
                                + " provider"),
                "closed",
                number(
                        c,
                        "SELECT COUNT(*) FROM employer_demands WHERE closed_on=? AND"
                                + " close_reason<>'REVISED'",
                        day));
    }

    /** After retention, a report keeps its counts, but never reconstructs expired evidence. */
    @SuppressWarnings("unchecked")
    public static void expand(Connection c, Map<String, Object> report) throws SQLException {
        if (!(report.get("demands") instanceof Map<?, ?> stored)) return;
        var summary = (Map<String, Object>) stored;
        var ids = (List<Number>) summary.remove("ids");
        var result = new ArrayList<Map<String, Object>>();
        if (ids != null && !ids.isEmpty()) {
            Map<Long, Map<String, Object>> byId = new HashMap<>();
            for (var row :
                    rows(
                            c,
                            """
                        SELECT id,org_id,organisation,kind,sector,tag,title,source_url,published_at,deadline,first_seen,
                        observed_on,event_kind,source_id,closed_on,close_reason,evidence FROM employer_demands WHERE id IN (
                        """
                                    + marks(ids.size())
                                    + ")",
                            ids.toArray())) {
                String evidence = (String) row.remove("evidence");
                if (evidence != null) row.put("details", decode(evidence, MAP));
                byId.put(id(row, "id"), row);
            }
            for (var key : ids) {
                if (byId.containsKey(key.longValue())) result.add(byId.get(key.longValue()));
            }
        }
        summary.put("items", result);
        summary.put("expiredDetails", ids == null ? 0 : ids.size() - result.size());
    }

    /**
     * Minimal read-only feed for the portfolio. Never advertise an old, failed or closed result.
     */
    public static Map<String, Object> highlights(Connection c, LocalDate today)
            throws SQLException {
        var last =
                one(
                        c,
                        "SELECT observed_on AS day,report_json FROM daily_intelligence_reports"
                            + " WHERE observed_on<=? AND (snapshot_file_id IS NULL OR"
                            + " snapshot_file_id IN (SELECT file_id FROM sponsor_snapshots WHERE"
                            + " valid=1)) ORDER BY observed_on DESC,revision DESC LIMIT 1",
                        today.toString());
        var picks = new ArrayList<Map<String, Object>>();
        if (last == null || str(last, "day").compareTo(today.minusDays(1).toString()) < 0) {
            return object("day", null, "items", picks);
        }
        Map<String, Object> report = decode(str(last, "report_json"), MAP);
        expand(c, report);
        var verified = new HashSet<String>();
        for (var check : checks(c, today.toString())) {
            if (Set.of("UPDATED", "NO_DATA_CHANGE").contains(str(check, "status"))) {
                verified.add(str(check, "source_id"));
            }
        }
        var seen = new HashSet<String>();
        if (report.get("demands") instanceof Map<?, ?> summary
                && summary.get("items") instanceof List<?> items) {
            int procurement = 0;
            long employers =
                    items.stream()
                            .filter(
                                    x ->
                                            x instanceof Map<?, ?> r
                                                    && "HIRING".equals(r.get("kind"))
                                                    && r.get("closed_on") == null
                                                    && verified.contains(r.get("source_id")))
                            .map(x -> ((Map<?, ?>) x).get("organisation"))
                            .distinct()
                            .count();
            for (var item : items) {
                if (!(item instanceof Map<?, ?> row)
                        || row.get("closed_on") != null
                        || !verified.contains(row.get("source_id"))
                        || row.get("deadline") instanceof String deadline
                                && !Instant.parse(deadline).isAfter(Instant.now())
                        || !(row.get("details") instanceof Map<?, ?> details)
                        || !(details.get("tasks") instanceof List<?> tasks)
                        || tasks.isEmpty()
                        || !seen.add(row.get("organisation").toString())) {
                    continue;
                }
                if ("PROCUREMENT".equals(row.get("kind"))
                        && ++procurement > 8 - Math.min(4, employers)) {
                    continue;
                }
                picks.add(
                        object(
                                "organisation",
                                row.get("organisation"),
                                "kind",
                                row.get("kind"),
                                "title",
                                row.get("title"),
                                "topic",
                                row.get("tag"),
                                "deadline",
                                row.get("deadline"),
                                "url",
                                row.get("source_url"),
                                "details",
                                details));
                if (picks.size() == 8) break;
            }
        }
        return object("day", last.get("day"), "items", picks);
    }
}
