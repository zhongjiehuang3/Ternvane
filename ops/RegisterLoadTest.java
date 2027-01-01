package uk.employment.radar;

import uk.employment.radar.model.Db;
import uk.employment.radar.service.SyncService;
import uk.employment.radar.source.Official;
import uk.employment.radar.source.SponsorRegister;

import java.nio.file.*;
import java.time.LocalDate;

import static uk.employment.radar.model.Db.*;

/** Full-size integration test. Never touches configured application data. */
public class RegisterLoadTest {
    public static void main(String[] args) throws Exception {
        Path input = Path.of(args[0]).toRealPath();
        var day = Official.dateIn(input.getFileName().toString());
        Path tmp = Path.of(args[1]).toRealPath();
        if (!tmp.getFileName().toString().startsWith("radar-test-")) {
            throw new IllegalArgumentException();
        }
        var settings =
                Files.writeString(
                        tmp.resolve("only-test.properties"),
                        "archive="
                                + tmp
                                + "\ndb.url=jdbc:sqlite:"
                                + tmp.resolve("only-test.sqlite")
                                + "\n");
        var config = new Config(settings);
        try (var db = new Db(config)) {
            var official = new Official(db);
            official.register();
            var register = new SponsorRegister(db, official);
            Path full = Files.copy(input, tmp.resolve("full.csv"));
            Path subset = tmp.resolve("subset.csv");
            try (var r = Files.newBufferedReader(full);
                    var w = Files.newBufferedWriter(subset)) {
                w.write(r.readLine() + "\n");
                r.readLine();
                for (String line; (line = r.readLine()) != null; ) w.write(line + "\n");
            }
            for (int i = 0; i < 2; i++) {
                Path csv = i == 0 ? subset : full;
                LocalDate testDay = i == 0 ? day.minusDays(1) : day;
                String date = testDay.toString(), name = csv.getFileName().toString();
                long size = Files.size(csv);
                String digest = Official.digest(csv);
                long file =
                        db.read(
                                c ->
                                        insert(
                                                c,
                                                """
                     INSERT INTO source_files(source_id,version_key,url,published_on,fetched_at,sha256,file_bytes,archive_path,status)
                     VALUES ('sponsor',?,?,?,?,?,?,?,'ARCHIVED')
                     """,
                                                name,
                                                Official.GOV,
                                                date,
                                                now(),
                                                digest,
                                                size,
                                                name));
                var ref =
                        new Official.FileRef(
                                file,
                                "sponsor",
                                date,
                                name,
                                Official.GOV,
                                digest,
                                size,
                                name,
                                "ARCHIVED");
                System.out.println("TEST " + register.importFile(ref, (phase, a, b, count) -> {}));
            }
            long events =
                    db.read(
                            c ->
                                    number(
                                            c,
                                            "SELECT COUNT(*) FROM sponsor_status_history WHERE event_type='ENTRY'"));
            long exits =
                    db.read(
                            c ->
                                    number(
                                            c,
                                            "SELECT COUNT(*) FROM sponsor_status_history WHERE event_type='EXIT'"));
            if (events != 1 || exits != 0) {
                throw new IllegalStateException("Unexpected delta in test database");
            }
            new SyncService(db).rollbackSponsor();
            if (db.<Long>read(
                            c -> number(c, "SELECT COUNT(*) FROM sponsor_snapshots WHERE valid=1"))
                    != 1) {
                throw new IllegalStateException("Rollback failure");
            }
            System.out.println("PASS full-scale isolated import, delta and rollback");
        }
    }
}
