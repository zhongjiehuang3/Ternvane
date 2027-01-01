package uk.employment.radar.service;

import uk.employment.radar.Config;
import uk.employment.radar.model.Db;
import uk.employment.radar.source.CompanyApi;
import uk.employment.radar.source.Hiring;

import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.logging.Logger;

import static uk.employment.radar.model.Db.*;

public final class Scheduler {
    private static final Logger LOG = Logger.getLogger(Scheduler.class.getName());
    private static final LocalTime API_TIME = LocalTime.of(23, 35);
    private static final Map<String, String> DEFAULTS;

    static {
        var plan = new LinkedHashMap<String, String>();
        plan.put("accounts", "08:00");
        plan.put("basic", "12:00");
        plan.put("sponsor", "18:00");
        plan.put("match", "20:00");
        plan.put("charts", "21:00");
        plan.put("demand", "21:25");
        plan.put("maintenance", "21:50");
        plan.put("report", "22:00");
        plan.put("retry", "23:00");
        DEFAULTS = Collections.unmodifiableMap(plan);
    }

    private final Db db;
    private final SyncService sync;
    private final CompanyApi api;

    public Scheduler(Db db) {
        this.db = db;
        sync = new SyncService(db);
        api = new CompanyApi(db);
    }

    public static Map<String, String> schedule(Config config) {
        var times = new LinkedHashMap<String, String>();
        DEFAULTS.forEach((task, time) -> times.put(task, config.get("schedule." + task, time)));
        return times;
    }

    private boolean recoverInterrupted() throws Exception {
        return sync.exclusive(
                () ->
                        db.read(
                                c ->
                                        update(
                                                c,
                                                """
                        UPDATE admin_commands SET command_status='FAILED', outcome='Interrupted. Inspect runs before repeating', finished_at=?
                        WHERE command_status='RUNNING' AND queued_at<?
                        """,
                                                now(),
                                                Instant.now()
                                                        .minus(Duration.ofMinutes(5))
                                                        .toString())));
    }

    /** A busy writer or an unfinished slot must be checked again on the next timer tick. */
    public Instant runOnce() throws Exception {
        if (!recoverInterrupted()) return Instant.EPOCH;
        tick();
        return nextWake(ZonedDateTime.now(db.config.zone));
    }

    public Instant nextWake(ZonedDateTime now) throws SQLException {
        var times = schedule(db.config);
        if (api.enabled()) times.put("api", API_TIME.plusSeconds(1).toString());
        var day = now.toLocalDate();
        Instant next = Instant.MAX;
        for (var rule : times.entrySet()) {
            if (rule.getValue().equalsIgnoreCase("off")) continue;
            LocalTime time = LocalTime.parse(rule.getValue());
            String slot = day + "/" + rule.getKey();
            boolean recorded =
                    db.read(
                                    c ->
                                            number(
                                                    c,
                                                    "SELECT COUNT(*) FROM data_sync_runs WHERE"
                                                        + " slot=?",
                                                    slot))
                            > 0;
            LocalDateTime local = (recorded ? day.plusDays(1) : day).atTime(time);
            // The existing wall-clock comparison runs skipped spring times as soon as the gap ends.
            var transition = now.getZone().getRules().getTransition(local);
            Instant target =
                    transition != null && transition.isGap()
                            ? transition.getInstant()
                            : local.atZone(now.getZone()).toInstant();
            if (!target.isAfter(now.toInstant())) return Instant.EPOCH;
            if (target.isBefore(next)) next = target;
        }
        if (exploring(times)) {
            var batch = Instant.ofEpochSecond((now.toEpochSecond() / 600 + 1) * 600);
            if (batch.isBefore(next)) next = batch;
        }
        return next;
    }

    public void run() throws InterruptedException {
        try {
            recoverInterrupted();
        } catch (Exception e) {
            LOG.warning("Checking previous commands: " + SyncService.message(e));
        }
        while (!Thread.currentThread().isInterrupted()) {
            try {
                tick();
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                LOG.warning(() -> "Scheduler cycle failed: " + SyncService.message(e));
            }
            Thread.sleep(35_000);
        }
    }

    private boolean exploring(Map<String, String> times) {
        return !"off".equalsIgnoreCase(times.get("demand"))
                && db.config.integer("hiring.batch.seconds", 150) > 0;
    }

    public void tick() throws Exception {
        var now = ZonedDateTime.now(db.config.zone);
        String today = now.toLocalDate().toString();
        processCommands();
        var times = schedule(db.config);
        for (var rule : times.entrySet()) {
            String task = rule.getKey();
            if (rule.getValue().equalsIgnoreCase("off")) continue;
            LocalTime time = LocalTime.parse(rule.getValue());
            if (now.toLocalTime().isBefore(time)) continue;
            String slot = today + "/" + task;
            if (db.read(c -> number(c, "SELECT COUNT(*) FROM data_sync_runs WHERE slot=?", slot))
                    > 0) {
                continue;
            }
            if (task.equals("retry")
                    && db.read(
                                    c ->
                                            number(
                                                    c,
                                                    """
                        SELECT COUNT(*) FROM data_sync_runs r WHERE r.id IN (
                        SELECT MAX(id) FROM data_sync_runs WHERE started_at>=? GROUP BY source_id)
                        AND r.status='FAILED'
                        """,
                                                    now.toLocalDate()
                                                            .atStartOfDay(db.config.zone)
                                                            .toInstant()
                                                            .toString()))
                            == 0) {
                sync.exclusive(
                        () ->
                                sync.stage(
                                        "retry",
                                        slot,
                                        p ->
                                                new SyncService.Result(
                                                        "NO_DATA_CHANGE",
                                                        "No unresolved failure for this cycle",
                                                        null,
                                                        null)));
            } else {
                sync.sync(task, slot);
            }
        }
        // Run short, resumable batches after scheduled work. Yield to imminent daily jobs.
        if (exploring(times) && new Hiring(db).due()) {
            long bucket = Instant.now().getEpochSecond() / 600;
            String scanSlot = "explore/" + bucket;
            var clock = ZonedDateTime.now(db.config.zone);
            boolean imminent =
                    times.values().stream()
                            .filter(t -> !"off".equalsIgnoreCase(t))
                            .map(LocalTime::parse)
                            .mapToLong(
                                    t ->
                                            Math.floorMod(
                                                    t.toSecondOfDay()
                                                            - clock.toLocalTime().toSecondOfDay(),
                                                    86400))
                            .anyMatch(delta -> delta <= 270);
            if (!imminent
                    && db.read(
                                    c ->
                                            one(
                                                    c,
                                                    "SELECT id FROM data_sync_runs WHERE slot=?"
                                                        + " LIMIT 1",
                                                    scanSlot))
                            == null) {
                sync.sync("explore", scanSlot);
            }
        }
        if (api.enabled() && now.toLocalTime().isAfter(API_TIME)) {
            String slot = today + "/api";
            if (db.read(c -> number(c, "SELECT COUNT(*) FROM data_sync_runs WHERE slot=?", slot))
                    == 0) {
                sync.exclusive(
                        () ->
                                sync.stage(
                                        "api",
                                        slot,
                                        p -> {
                                            // Supplement a bounded group of stale or risk-relevant
                                            // verified profiles only.
                                            var list =
                                                    db.read(
                                                            c ->
                                                                    rows(
                                                                            c,
                                                                            """
                        SELECT DISTINCT m.company_number FROM risk_events r
                        JOIN company_identity_matches m ON m.org_id=r.org_id AND m.end_on IS NULL
                        WHERE r.closed_on IS NULL AND m.company_number IS NOT NULL
                        AND NOT EXISTS (SELECT 1 FROM api_cache q WHERE q.resource_key=CONCAT('/company/',m.company_number) AND q.stored_at>=?)
                        ORDER BY m.company_number LIMIT 5
                        """,
                                                                            Instant.now()
                                                                                    .minus(
                                                                                            Duration
                                                                                                    .ofDays(
                                                                                                            7))
                                                                                    .toString()));
                                            for (var profile : list) {
                                                api.verify(str(profile, "company_number"));
                                            }
                                            return new SyncService.Result(
                                                    list.isEmpty() ? "NO_DATA_CHANGE" : "UPDATED",
                                                    "Supplemental checks: " + list.size(),
                                                    null,
                                                    (long) list.size());
                                        }));
            }
        }
    }

    private void processCommands() throws Exception {
        var waiting =
                db.read(
                        c ->
                                one(
                                        c,
                                        "SELECT * FROM admin_commands WHERE command_status='QUEUED'"
                                            + " ORDER BY id LIMIT 1"));
        if (waiting == null) return;
        long id = id(waiting, "id");
        if (!db.transaction(
                c ->
                        update(
                                        c,
                                        "UPDATE admin_commands SET command_status='RUNNING' WHERE"
                                            + " id=? AND command_status='QUEUED'",
                                        id)
                                == 1)) {
            return;
        }
        try {
            var args = JSON.readTree(str(waiting, "arguments"));
            switch (str(waiting, "command_type")) {
                case "sync" -> {
                    if (!sync.sync(args.path("task").asText(), "manual/" + id)) {
                        throw new IllegalStateException(
                                "Sync busy or a stage failed. See sync runs.");
                    }
                }
                case "rollback" -> {
                    sync.rollbackSponsor();
                    if (!sync.sync("charts", "manual/" + id)
                            || !sync.sync("report", "manual-report/" + id)) {
                        throw new IllegalStateException(
                                "Register restored. Check the follow-up calculation.");
                    }
                }
                case "verify" -> {
                    if (!sync.exclusive(
                            () -> {
                                if (!sync.stage(
                                        "api",
                                        null,
                                        p -> {
                                            api.verify(args.path("number").asText());
                                            return new SyncService.Result(
                                                    "UPDATED",
                                                    "Cached supplemental Companies House facts",
                                                    null,
                                                    1L);
                                        })) {
                                    throw new IllegalStateException(
                                            "Companies House verification failed. See sync runs.");
                                }
                            })) {
                        throw new IllegalStateException("Sync is busy");
                    }
                }
                case "review" -> {
                    long org = args.path("organisation").asLong();
                    String company = args.path("number").asText("");
                    String note = args.path("note").asText("");
                    if (!sync.exclusive(() -> saveReview(org, company, note))) {
                        throw new IllegalStateException("Sync is busy");
                    }
                    if (!sync.sync("match", "manual/" + id)) {
                        throw new IllegalStateException(
                                "Review saved. Match sync needs attention.");
                    }
                }
                default -> throw new IllegalArgumentException("Unknown administrative request");
            }
            done(id, "COMPLETE", "Completed");
        } catch (Exception error) {
            done(id, "FAILED", SyncService.shorten(SyncService.message(error), 500));
        }
    }

    private void saveReview(long org, String company, String note) throws Exception {
        if (!company.isBlank() && !company.matches("[A-Z0-9]{8}")) {
            throw new IllegalArgumentException("Invalid company number");
        }
        db.transaction(
                c -> {
                    if (number(c, "SELECT COUNT(*) FROM organisations WHERE id=?", org) != 1) {
                        throw new IllegalArgumentException("Organisation unknown");
                    }
                    if (!company.isBlank()
                            && number(
                                            c,
                                            "SELECT COUNT(*) FROM company_profiles WHERE"
                                                + " company_number=?",
                                            company)
                                    != 1) {
                        throw new IllegalArgumentException(
                                "Choose a verified company candidate from the archived bulk"
                                    + " profile");
                    }
                    String day = db.config.today().toString();
                    update(
                            c,
                            "DELETE FROM identity_reviews WHERE org_id=? AND reviewed_on=?",
                            org,
                            day);
                    update(
                            c,
                            "INSERT INTO identity_reviews VALUES (?,?,?,?,?)",
                            org,
                            day,
                            now(),
                            company.isBlank() ? null : company,
                            SyncService.shorten(note, 600));
                    return null;
                });
    }

    private void done(long id, String status, String outcome) throws SQLException {
        db.read(
                c ->
                        update(
                                c,
                                "UPDATE admin_commands SET command_status=?,outcome=?,finished_at=?"
                                    + " WHERE id=?",
                                status,
                                outcome,
                                now(),
                                id));
    }
}
