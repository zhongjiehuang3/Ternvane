package uk.employment.radar.source;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import uk.employment.radar.QueueFixture;
import uk.employment.radar.service.Scheduler;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static uk.employment.radar.model.Db.*;

class DiscoveryTest {
    @TempDir Path root;

    @Test
    void checkpointsSurviveNewRunsAndHintChanges() throws Exception {
        var companies = new TreeMap<String, Hiring.Employer>();
        for (long i = 1; i <= 999; i++) {
            companies.put("fixture" + i, new Hiring.Employer(i, "" + i, "Fixture " + i));
        }
        try (var db = QueueFixture.open(root)) {
            new Hiring(db)
                    .reconcile(new TreeMap<>(companies), Set.of(3L), Map.of(), Map.of(), true);
            db.read(
                    c ->
                            update(
                                    c,
                                    "UPDATE hiring_scan SET"
                                        + " scan_state='NO_MATCH',checked_on='2027-01-01',due_at='2099-01-31T00:00:00Z'"
                                        + " WHERE org_id<>3"));
        }
        try (var db = QueueFixture.open(root)) {
            var hiring = new Hiring(db);
            hiring.reconcile(new TreeMap<>(companies), Set.of(3L), Map.of(), Map.of(), true);
            assertFalse(hiring.due());
            companies.remove("fixture2");
            hiring.reconcile(
                    new TreeMap<>(companies),
                    Set.of(3L),
                    Map.of(),
                    Map.of(1L, List.of("https://jobs.lever.co/fixture1")),
                    true);
            assertTrue(hiring.due());
            hiring.reconcile(new TreeMap<>(companies), Set.of(3L), Map.of(), Map.of(), false);
            try (var c = db.open()) {
                assertEquals(998, number(c, "SELECT COUNT(*) FROM hiring_scan"));
                assertEquals(
                        1,
                        number(
                                c,
                                "SELECT COUNT(*) FROM hiring_scan WHERE priority=0 AND"
                                    + " scan_state='PENDING'"));
                assertEquals(
                        996,
                        number(c, "SELECT COUNT(*) FROM hiring_scan WHERE scan_state='NO_MATCH'"));
                assertEquals(
                        1, number(c, "SELECT COUNT(*) FROM hiring_scan WHERE scan_state='LINKED'"));
            }
            var clock = ZonedDateTime.parse("2027-01-01T00:06:23Z");
            assertEquals(Instant.parse("2027-01-01T00:10:00Z"), new Scheduler(db).nextWake(clock));
        }
    }

    @Test
    void ambiguousNamesNeverEnterQueue() throws Exception {
        try (var db = QueueFixture.open(root)) {
            for (int i = 1; i <= 4; i++) {
                int id = i;
                String name = i <= 2 ? "Twin Example" : "Fixture " + i;
                db.read(
                        c ->
                                update(
                                        c,
                                        "INSERT INTO"
                                            + " market_index(id,name,company_name,company_number,search_name,first_seen,town,county,town_key,county_key,start_on,a_worker,skilled_worker,ratings,routes)"
                                            + " VALUES (?,?,?,?,'','','','','','','',1,1,'','')",
                                        id,
                                        name,
                                        name.equals("Fixture 4") ? "Different" : name,
                                        "01234567"));
            }
            assertEquals(Set.of("fixture3"), Hiring.registry(db).keySet());
        }
    }
}
