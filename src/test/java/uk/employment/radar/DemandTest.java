package uk.employment.radar;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import uk.employment.radar.model.Db;
import uk.employment.radar.service.DemandCollector;
import uk.employment.radar.service.StorageMonitor;
import uk.employment.radar.source.DemandFeeds;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static uk.employment.radar.model.Db.*;

class DemandTest {
    @TempDir Path root;

    Db openDb() throws Exception {
        var file =
                Files.writeString(
                        root.resolve("test.properties"),
                        "archive="
                                + root
                                + "\ndb.url=jdbc:sqlite:"
                                + root.resolve("data.db")
                                + "\narchive.reserve.gib=1000000\n");
        return new Db(new Config(file));
    }

    private static final String NOTICE =
            """
            {"ocid":"ocds-123","id":"000111-2026","date":"2026-04-02T13:00:00+01:00","tag":["tender"],
            "buyer":{"name":"UK Services Ltd","id":"GB-COH-12345678"},
            "tender":{"status":"active","title":"Invoice capture","description":"Supply OCR software to process 300 invoices per day. Contact name@example.org for help.",
            "tenderPeriod":{"endDate":"2099-06-01T12:00:00Z"},"expressionOfInterestDeadline":"2099-05-10T09:00:00Z",
            "value":{"amount":65000,"currency":"GBP"},"lots":[{"suitability":{"sme":true}}]}}
            """;
    private static final String BOARD =
            """
            {"jobs":[{"id":42,"location":{"name":"London, UK"},"title":"Data engineer",
             "updated_at":"2026-05-12T11:12:00Z","content":"&lt;p&gt;Salary £50,000–£60,000&lt;/p&gt;&lt;li&gt;Build data pipelines for invoice processing and daily reports.&lt;/li&gt;<p>Email hr@example.org to apply.</p>"},
             {"id":43,"location":{"name":"Paris"},"title":"Manager"}],"meta":{"total":2}}
            """;

    @Test
    void procurementPaginationTracksLatestAndRejectsBrokenPages() throws Exception {
        var item = DemandFeeds.tender(JSON.readTree(NOTICE));
        assertEquals("2026-04-02T12:00:00Z", item.published());
        assertEquals("2099-05-10T09:00:00Z", item.deadline());
        assertEquals("Document extraction", item.details().get("topic"));
        assertEquals("300 invoices", item.details().get("volume"));
        assertEquals("65000", item.details().get("amount"));
        assertEquals(true, item.details().get("sme"));
        assertFalse(encode(item.details()).contains("example.org"));
        var newer =
                JSON.readTree(
                        NOTICE.replace("2026-04-02", "2026-04-03").replace("active", "cancelled"));
        var next = "https://www.find-tender.service.gov.uk/api/1.0/ocdsReleasePackages?cursor=a";
        var page1 =
                JSON.valueToTree(object("releases", List.of(newer), "links", object("next", next)));
        var page2 = JSON.valueToTree(object("releases", List.of(JSON.readTree(NOTICE))));
        var records =
                DemandFeeds.fetch(
                        "fts",
                        Instant.EPOCH,
                        Instant.now(),
                        url -> url.equals(next) ? page2 : page1);
        assertEquals(1, records.size());
        assertEquals("CANCELLED", records.getFirst().reason());
        assertThrows(
                IOException.class,
                () -> DemandFeeds.fetch("fts", Instant.EPOCH, Instant.now(), url -> page1));
        assertThrows(
                IOException.class,
                () ->
                        DemandFeeds.fetch(
                                "fts",
                                Instant.EPOCH,
                                Instant.now(),
                                url ->
                                        JSON.valueToTree(
                                                object(
                                                        "releases",
                                                        List.of(),
                                                        "links",
                                                        object("next", "https://example.org")))));
    }

    @Test
    void boardIsCompleteUkOnlyAndDoesNotImplyPurchase() throws Exception {
        var rows = DemandFeeds.vacancies("monzo", JSON.readTree(BOARD));
        assertEquals(1, rows.size());
        var details = rows.getFirst().details();
        assertEquals("£50,000–£60,000", details.get("pay"));
        assertFalse(details.containsKey("amount"));
        assertFalse(encode(details).contains("hr@"));
        assertThrows(
                IOException.class,
                () ->
                        DemandFeeds.vacancies(
                                "monzo", JSON.readTree(BOARD.replace("total\":2", "total\":3"))));
        assertThrows(
                IOException.class,
                () ->
                        DemandFeeds.vacancies(
                                "monzo",
                                JSON.readTree(BOARD.replace("London, UK", "London, Ontario"))));
        try (var db = openDb();
                var c = db.open()) {
            var worker = new DemandCollector(db);
            var at = Instant.parse(now());
            worker.apply("monzo", rows, at, at);
            assertThrows(
                    IllegalArgumentException.class, () -> worker.apply("monzo", List.of(), at, at));
            assertEquals(
                    1,
                    number(
                            c,
                            "SELECT count(*) FROM employer_demands WHERE kind='HIRING' AND"
                                + " closed_on IS NULL"));
            var changed = DemandFeeds.vacancies("monzo", JSON.readTree(BOARD.replace("42", "47")));
            worker.apply("monzo", changed, at, at);
            assertEquals(
                    1,
                    number(
                            c,
                            "SELECT count(*) FROM employer_demands WHERE close_reason='REMOVED'"));
        }
    }

    @Test
    void revisionsDoNotRewriteDailyEvidenceAndRetentionPropagatesToOldReports() throws Exception {
        try (var db = openDb();
                var c = db.open()) {
            var collector = new DemandCollector(db);
            var at = Instant.parse(now());
            var day = db.config.today();
            var item = DemandFeeds.tender(JSON.readTree(NOTICE));
            collector.apply("fts", List.of(item), at, at);
            collector.apply("fts", List.of(item), at, at);
            assertEquals(1, number(c, "SELECT COUNT(*) FROM employer_demands"));
            update(
                    c,
                    "INSERT INTO data_sync_runs(source_id,started_at,finished_at,status,stage)"
                        + " VALUES ('fts',?,?,'UPDATED','complete')",
                    now(),
                    now());
            var snap = DemandCollector.snapshot(c, day.toString());
            assertEquals(1L, snap.get("count"));
            assertFalse(encode(snap).contains("OCR"));
            update(
                    c,
                    "INSERT INTO daily_intelligence_reports VALUES(?,1,?,NULL,?)",
                    day.toString(),
                    now(),
                    encode(object("demands", snap)));
            assertEquals(1, ((List<?>) DemandCollector.highlights(c, day).get("items")).size());
            assertTrue(
                    ((List<?>) DemandCollector.highlights(c, day.plusDays(2)).get("items"))
                            .isEmpty());
            update(c, "UPDATE data_sync_runs SET status='FAILED'");
            assertTrue(((List<?>) DemandCollector.highlights(c, day).get("items")).isEmpty());
            update(c, "UPDATE data_sync_runs SET status='UPDATED'");
            var revised =
                    DemandFeeds.tender(
                            JSON.readTree(
                                    NOTICE.replace("65000", "72000")
                                            .replace("2026-04-02", "2026-04-04")));
            collector.apply("fts", List.of(revised), at, at);
            collector.apply("fts", List.of(item), at, at);
            assertEquals(
                    1,
                    number(
                            c,
                            "SELECT COUNT(*) FROM employer_demands WHERE close_reason='REVISED'"));
            assertTrue(((List<?>) DemandCollector.highlights(c, day).get("items")).isEmpty());
            var maintenance = new StorageMonitor(db);
            for (int days : List.of(89, 90, 365)) {
                maintenance.cleanup(day.plusDays(days));
                var view = object("demands", new LinkedHashMap<>(snap));
                DemandCollector.expand(c, view);
                assertEquals(days < 90, encode(view).contains("65000"));
                assertFalse(encode(view).contains("72000"));
                assertEquals(days < 365, encode(view).contains("Invoice capture"));
            }
            assertEquals(
                    1, number(c, "SELECT COUNT(*) FROM employer_demands WHERE closed_on IS NULL"));
            assertEquals(1, number(c, "SELECT SUM(additions) FROM demand_monthly"));
            assertEquals(1, number(c, "SELECT SUM(revisions) FROM demand_monthly"));
            assertEquals(0, number(c, "SELECT SUM(withdrawals) FROM demand_monthly"));
        }
    }

    @Test
    void cleanupOnlyTouchesStaleOwnedFilesAndOrdinaryProgress() throws Exception {
        try (var db = openDb();
                var c = db.open()) {
            var monitor = new StorageMonitor(db);
            var day = db.config.today();
            var dir = Files.createDirectories(root.resolve(".partial"));
            var old = Files.writeString(dir.resolve("a".repeat(64) + ".part"), "stale");
            var other = Files.writeString(dir.resolve("keep.log"), "recovery");
            var recent = Files.writeString(dir.resolve("b".repeat(64) + ".http"), "current");
            var link = Files.createSymbolicLink(dir.resolve("c".repeat(64) + ".part"), other);
            for (var file : List.of(old, other)) {
                Files.setLastModifiedTime(file, FileTime.fromMillis(0));
            }
            for (String state : List.of("FAILED", "UPDATED")) {
                update(
                        c,
                        "INSERT INTO"
                            + " data_sync_runs(source_id,started_at,finished_at,status,stage,detail)"
                            + " VALUES('charts','2000-01-01','2000-01-01',?,'complete','detail')",
                        state);
            }
            update(c, "INSERT INTO api_cache VALUES('expired',200,'2000-01-01','{}')");
            monitor.cleanup(day);
            assertFalse(Files.exists(old));
            assertTrue(Files.exists(other));
            assertTrue(Files.exists(recent));
            assertTrue(Files.isSymbolicLink(link));
            assertEquals(0, number(c, "SELECT COUNT(*) FROM api_cache"));
            assertEquals(
                    1,
                    number(
                            c,
                            "SELECT COUNT(*) FROM data_sync_runs WHERE detail='detail' AND"
                                + " status='FAILED'"));
            assertEquals(
                    1,
                    number(
                            c,
                            "SELECT COUNT(*) FROM data_sync_runs WHERE detail IS NULL AND"
                                + " status='UPDATED'"));
            monitor.measure(day);
            var first = StorageMonitor.summary(c, day.toString());
            assertNull(first.get("growth1"));
            assertEquals("CRITICAL", first.get("alert_level"));
            for (int n : List.of(1, 7, 30)) {
                update(
                        c,
                        "INSERT INTO storage_daily SELECT"
                            + " ?,measured_at,data_bytes-?,index_bytes,archive_bytes,free_bytes+700000,reserve_bytes,warning_bytes,alert_level,actions"
                            + " FROM storage_daily WHERE observed_on=?",
                        day.minusDays(n).toString(),
                        n,
                        day.toString());
            }
            var trend = StorageMonitor.summary(c, day.toString());
            for (int n : List.of(1, 7, 30)) assertEquals((long) n, trend.get("growth" + n));
            assertEquals(true, trend.get("forecastWarning"));
        }
    }
}
