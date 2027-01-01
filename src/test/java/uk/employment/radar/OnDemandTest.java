package uk.employment.radar;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import uk.employment.radar.model.Db;
import uk.employment.radar.service.Scheduler;
import uk.employment.radar.service.SyncService;
import uk.employment.radar.source.Official;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static uk.employment.radar.model.Db.*;

class OnDemandTest {
    @TempDir Path root;

    private Path config(String overrides) throws Exception {
        return Files.writeString(
                root.resolve("test.properties"),
                "archive="
                        + root
                        + "\ndb.url=jdbc:sqlite:"
                        + root.resolve("test.db")
                        + "\ntimezone=Europe/London\n"
                        + "schedule.accounts=off\nschedule.basic=off\nschedule.sponsor=off\n"
                        + "schedule.match=off\nschedule.charts=off\nschedule.report=off\n"
                        + "schedule.retry=off\nschedule.demand=off\nschedule.maintenance=off\n"
                        + overrides);
    }

    private static ZonedDateTime london(String instant) {
        return Instant.parse(instant).atZone(ZoneId.of("Europe/London"));
    }

    private void runWorker(Path settings, Path next) throws Exception {
        var proc =
                new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-Xms32m",
                        "-Xmx384m",
                        "-XX:+UseSerialGC",
                        "-cp",
                        System.getProperty("java.class.path"),
                        RadarMain.class.getName(),
                        "once",
                        next.toString());
        proc.environment().keySet().removeIf(k -> k.startsWith("RADAR_"));
        proc.environment().put("RADAR_CONFIG", settings.toString());
        var log = root.resolve("worker.log");
        var child =
                proc.directory(root.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(log.toFile())
                        .start();
        try {
            assertTrue(
                    child.waitFor(30, TimeUnit.SECONDS), "Worker should exit after its last job");
            assertEquals(0, child.exitValue(), Files.readString(log));
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor();
        }
    }

    @Test
    void runsDueSlotsOnceAndClosesBetweenInvocations() throws Exception {
        var settings =
                config("schedule.charts=00:00\nschedule.report=00:00\nschedule.retry=00:00\n");
        var next = root.resolve("next");
        for (int i = 0; i < 2; i++) {
            runWorker(settings, next);
            assertTrue(
                    Long.parseLong(Files.readString(next).trim()) > Instant.now().getEpochSecond());
            try (var db = new Db(new Config(settings))) {
                assertEquals(
                        3L, db.<Long>read(c -> number(c, "SELECT COUNT(*) FROM data_sync_runs")));
                assertEquals(
                        1L,
                        db.<Long>read(
                                c ->
                                        number(
                                                c,
                                                "SELECT COUNT(*) FROM data_sync_runs WHERE source_id='retry' AND status='NO_DATA_CHANGE'")));
            }
        }
    }

    @Test
    void manualQueueAndInterruptedCommandAreHandledWithoutReplay() throws Exception {
        try (var db = new Db(new Config(config("")))) {
            new Official(db).register();
            db.read(
                    c ->
                            update(
                                    c,
                                    """
                INSERT INTO admin_commands(command_type,arguments,queued_at,command_status) VALUES
                ('sync','{"task":"charts"}','2020-01-01T05:00:00Z','QUEUED'),
                ('rollback','{}','2020-01-01T05:05:00Z','RUNNING')
                """));
            var worker = new Scheduler(db);
            assertEquals(Instant.MAX, worker.runOnce());
            worker.runOnce();
            assertEquals(
                    1L,
                    db.<Long>read(
                            c ->
                                    number(
                                            c,
                                            "SELECT COUNT(*) FROM admin_commands WHERE command_status='COMPLETE'")));
            assertEquals(
                    1L,
                    db.<Long>read(
                            c ->
                                    number(
                                            c,
                                            "SELECT COUNT(*) FROM admin_commands WHERE command_status='FAILED'")));
            assertEquals(
                    1L,
                    db.<Long>read(
                            c ->
                                    number(
                                            c,
                                            "SELECT COUNT(*) FROM data_sync_runs WHERE slot='manual/1'")));
        }
    }

    @Test
    void busyWriterDefersWorkUntilNextCheck() throws Exception {
        try (var db = new Db(new Config(config("schedule.charts=00:00\n")))) {
            var worker = new Scheduler(db);
            assertTrue(
                    new SyncService(db)
                            .exclusive(() -> assertEquals(Instant.EPOCH, worker.runOnce())));
            assertEquals(0L, db.<Long>read(c -> number(c, "SELECT COUNT(*) FROM data_sync_runs")));
            worker.runOnce();
            assertEquals(1L, db.<Long>read(c -> number(c, "SELECT COUNT(*) FROM data_sync_runs")));
        }
    }

    @Test
    void respectsLocalTimeMissingSlotsAndSummerTimeChanges() throws Exception {
        try (var db = new Db(new Config(config("schedule.report=01:30\n")))) {
            var worker = new Scheduler(db);
            assertEquals(
                    Instant.parse("2026-03-29T01:00:00Z"),
                    worker.nextWake(london("2026-03-29T00:00:00Z")));
            assertEquals(
                    Instant.parse("2026-07-01T00:30:00Z"),
                    worker.nextWake(london("2026-07-01T00:00:00Z")));
            assertEquals(Instant.EPOCH, worker.nextWake(london("2026-07-01T06:00:00Z")));
            assertEquals(
                    Instant.parse("2026-10-25T00:30:00Z"),
                    worker.nextWake(london("2026-10-25T00:10:00Z")));
        }
    }

    @Test
    void optionalApiTimeDoesNotNeedNetworkAccessToCalculate() throws Exception {
        try (var db = new Db(new Config(config("companies.house.api.key=test-only\n")))) {
            assertEquals(
                    Instant.parse("2026-12-14T23:35:01Z"),
                    new Scheduler(db).nextWake(london("2026-12-14T22:00:00Z")));
        }
    }
}
