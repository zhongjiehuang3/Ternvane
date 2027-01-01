package uk.employment.radar;

import uk.employment.radar.model.Db;

import java.nio.file.*;

public final class QueueFixture {
    public static Db open(Path root) throws Exception {
        Path config =
                Files.writeString(
                        root.resolve("test.properties"),
                        "db.url=jdbc:sqlite:"
                                + root.resolve("scan.db")
                                + "\narchive="
                                + root
                                + "\n");
        return new Db(new Config(config));
    }
}
