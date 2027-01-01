package uk.employment.radar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Properties;

public final class Config {
    private final Properties values = new Properties();
    public final Path archive;
    public final String url;
    public final String user;
    public final String password;
    public final ZoneId zone;
    public final boolean mysql;

    private final boolean environment;

    public Config() throws IOException {
        this(defaultPath(), true);
    }

    Config(Path path) throws IOException {
        this(path, false);
    }

    private static Path defaultPath() {
        String path = System.getenv("RADAR_CONFIG");
        if (path == null) {
            path =
                    System.getProperty(
                            "radar.config",
                            "/var/lib/application-cluster/app-config/ternvane.properties");
        }
        return Path.of(path);
    }

    private Config(Path path, boolean environment) throws IOException {
        this.environment = environment;
        if (Files.isRegularFile(path)) {
            try (var input = Files.newInputStream(path)) {
                values.load(input);
            }
        }
        archive = Path.of(get("archive", "data/archive")).toAbsolutePath().normalize();
        url = get("db.url", "jdbc:sqlite:" + Path.of("data/radar.sqlite").toAbsolutePath());
        user = get("db.user", "");
        password = get("db.password", "");
        zone = ZoneId.of(get("timezone", "Europe/London"));
        mysql = url.startsWith("jdbc:mysql:");
        if (!mysql && !url.startsWith("jdbc:sqlite:")) {
            throw new IllegalArgumentException("Use MySQL or SQLite");
        }
    }

    public String get(String key, String fallback) {
        if (!environment) return values.getProperty(key, fallback);
        String override =
                System.getenv("RADAR_" + key.toUpperCase(java.util.Locale.ROOT).replace('.', '_'));
        if (override == null) {
            return values.getProperty(key, fallback);
        }
        return override;
    }

    public int integer(String key, int fallback) {
        return Integer.parseInt(get(key, String.valueOf(fallback)));
    }

    public LocalDate today() {
        return LocalDate.now(zone);
    }
}
