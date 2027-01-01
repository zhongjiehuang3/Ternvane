package uk.employment.radar.model;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import uk.employment.radar.Config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

public final class Db implements AutoCloseable {
    public static final ObjectMapper JSON = new ObjectMapper();
    private final HikariDataSource pool;
    public final Config config;

    public Db(Config config) throws IOException, SQLException {
        this.config = config;
        if (!config.mysql) {
            Path file = Path.of(config.url.substring("jdbc:sqlite:".length()));
            Files.createDirectories(file.toAbsolutePath().getParent());
        }
        HikariConfig settings = new HikariConfig();
        settings.setJdbcUrl(config.url);
        if (config.mysql) {
            settings.setDriverClassName("com.mysql.cj.jdbc.Driver");
            settings.setUsername(config.user);
            settings.setPassword(config.password);
            settings.addDataSourceProperty("rewriteBatchedStatements", "true");
            settings.addDataSourceProperty("connectTimeout", "8000");
            settings.addDataSourceProperty(
                    "socketTimeout", config.get("db.socket.timeout.ms", "180000"));
        } else {
            settings.addDataSourceProperty("journal_mode", "WAL");
            settings.addDataSourceProperty("synchronous", "NORMAL");
            settings.addDataSourceProperty("busy_timeout", "15000");
        }
        settings.setMinimumIdle(0);
        settings.setMaximumPoolSize(config.integer("db.pool", 5));
        // The Tokyo host uses a longer timeout for the cross-region database connection.
        settings.setConnectionTimeout("4".equals(config.get("node.name", "")) ? 16_000 : 10_000);
        settings.setPoolName("radar-db");
        pool = new HikariDataSource(settings);
        try {
            if (Boolean.parseBoolean(config.get("db.migrate", "true"))) ensureSchema();
        } catch (IOException | SQLException | RuntimeException e) {
            pool.close();
            throw e;
        }
    }

    public Connection open() throws SQLException {
        return pool.getConnection();
    }

    public static String now() {
        // A fixed precision preserves chronological order in both engines.
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private void ensureSchema() throws IOException, SQLException {
        try (var connection = open()) {
            if (config.mysql
                    && number(connection, "SELECT GET_LOCK('employment_radar_schema_v1', 30)") != 1) {
                throw new SQLException("Unable to acquire schema lock");
            }
            try {
                try (var tables =
                        connection
                                .getMetaData()
                                .getTables(
                                        connection.getCatalog(), null, "system_settings", null)) {
                    if (tables.next()
                            && one(
                                            connection,
                                            "SELECT setting_value FROM system_settings"
                                                    + " WHERE setting_key='schema.version' AND setting_value='5'"
                                                    + " AND EXISTS (SELECT 1 FROM system_settings"
                                                    + " WHERE setting_key='schema.scan')")
                                    != null) {
                        return;
                    }
                }
                String ddl;
                try (var input =
                        Objects.requireNonNull(Db.class.getResourceAsStream("/schema.sql"))) {
                    ddl = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                }
                ddl =
                        ddl.replace(
                                        "@id@",
                                        config.mysql
                                                ? "BIGINT AUTO_INCREMENT PRIMARY KEY"
                                                : "INTEGER PRIMARY KEY AUTOINCREMENT")
                                .replace("@longtext@", config.mysql ? "MEDIUMTEXT" : "TEXT")
                                .replace(
                                        "@table@",
                                        config.mysql
                                                ? "ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin"
                                                : "");
                try (var statement = connection.createStatement()) {
                    for (String command : ddl.split(";")) {
                        if (!command.isBlank()) statement.execute(command);
                    }
                }
                index(connection, "data_sync_runs", "run_slot", "slot");
                index(connection, "hiring_scan", "scan_due", "due_at");
                index(connection, "hiring_scan", "scan_order", "priority,due_at,org_id");
                // This extension is additive. Do not rebuild v5 tables or invalidate an existing index.
                index(
                        connection,
                        "employer_demands",
                        "demand_lookup",
                        "source_id,reference_key,closed_on");
                index(connection, "employer_demands", "demand_active", "closed_on,kind,observed_on");
                index(connection, "employer_demands", "demand_month", "observed_on,sector");
                update(
                        connection,
                        ignore() + " INTO system_settings VALUES ('schema.demands','ready',?)",
                        now());
                update(
                        connection,
                        ignore() + " INTO system_settings VALUES ('schema.hiring','ready',?)",
                        now());
                update(
                        connection,
                        ignore() + " INTO system_settings VALUES ('schema.scan','ready',?)",
                        now());
                if (one(
                                connection,
                                "SELECT setting_value FROM system_settings"
                                        + " WHERE setting_key='schema.version' AND setting_value='5'")
                        != null) {
                    return;
                }
                if (config.mysql) {
                    update(
                            connection,
                            "ALTER TABLE industry_metrics MODIFY COLUMN sic VARCHAR(12) NOT NULL");
                }
                if (one(
                                connection,
                                "SELECT setting_value FROM system_settings WHERE setting_key='schema.version' AND setting_value='4'")
                        == null) {
                    update(
                            connection,
                            "DELETE FROM system_settings WHERE setting_key='market.index'");
                }
                index(connection, "market_index", "mi_company", "company_number");
                index(connection, "market_index", "mi_search", "search_name,id");
                index(connection, "market_index", "mi_sic", "sic");
                index(connection, "market_index", "mi_town", "town_key");
                index(connection, "market_index", "mi_county", "county_key");
                index(
                        connection,
                        "source_files",
                        "file_source_date",
                        "source_id,published_on,status");
                index(connection, "data_sync_runs", "run_source_slot", "source_id,slot,id");
                index(connection, "organisations", "org_search", "search_name,id");
                index(connection, "organisations", "org_town", "town_key,id");
                index(connection, "organisations", "org_county", "county_key,id");
                index(
                        connection,
                        "sponsor_snapshots",
                        "snapshot_date",
                        "valid,published_on,file_id");
                index(connection, "sponsor_roster", "roster_date", "start_on,end_on,org_id");
                index(connection, "sponsor_records", "record_active", "end_on,org_id");
                index(connection, "sponsor_status_history", "event_date", "event_on,event_type,id");
                index(connection, "sponsor_status_history", "event_org", "org_id,event_on");
                index(
                        connection,
                        "company_identity_matches",
                        "match_company",
                        "company_number,start_on,end_on");
                index(
                        connection,
                        "financial_reports",
                        "report_company",
                        "company_number,available_on,period_end");
                index(connection, "financial_reports", "report_file", "file_id");
                index(connection, "risk_events", "risk_org", "org_id,opened_on,closed_on");
                index(connection, "risk_events", "risk_dates", "opened_on,risk_type,closed_on");
                index(
                        connection,
                        "employer_score_history",
                        "score_day",
                        "observed_on,tier,rank_position");
                update(
                        connection,
                        ignore() + " INTO system_settings VALUES ('schema.version','5',?)",
                        now());
                update(
                        connection,
                        "UPDATE system_settings SET setting_value='5',updated_at=? WHERE setting_key='schema.version'",
                        now());
            } finally {
                if (config.mysql) {
                    number(connection, "SELECT RELEASE_LOCK('employment_radar_schema_v1')");
                }
            }
        }
    }

    private void index(Connection connection, String table, String name, String fields)
            throws SQLException {
        try (var existing =
                connection
                        .getMetaData()
                        .getIndexInfo(connection.getCatalog(), null, table, false, false)) {
            while (existing.next()) {
                if (name.equalsIgnoreCase(existing.getString("INDEX_NAME"))) return;
            }
        }
        update(connection, "CREATE INDEX " + name + " ON " + table + "(" + fields + ")");
    }

    @FunctionalInterface
    public interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    public <T> T read(Work<T> work) throws SQLException {
        try (var connection = open()) {
            return work.run(connection);
        }
    }

    public <T> T transaction(Work<T> work) throws SQLException {
        try (var connection = open()) {
            connection.setAutoCommit(false);
            try {
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
        }
    }

    public static PreparedStatement prepare(Connection connection, String sql, Object... values)
            throws SQLException {
        var statement = connection.prepareStatement(sql);
        try {
            bind(statement, values);
            return statement;
        } catch (SQLException | RuntimeException e) {
            statement.close();
            throw e;
        }
    }

    public static void bind(PreparedStatement statement, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
    }

    public static int update(Connection connection, String sql, Object... values)
            throws SQLException {
        try (var statement = prepare(connection, sql, values)) {
            return statement.executeUpdate();
        }
    }

    public static long insert(Connection connection, String sql, Object... values)
            throws SQLException {
        try (var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bind(statement, values);
            statement.executeUpdate();
            try (var keys = statement.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("Insert returned no key");
                return keys.getLong(1);
            }
        }
    }

    public static List<Map<String, Object>> rows(
            Connection connection, String sql, Object... values) throws SQLException {
        try (var statement = prepare(connection, sql, values);
                var result = statement.executeQuery()) {
            List<Map<String, Object>> rows = new ArrayList<>();
            var metadata = result.getMetaData();
            while (result.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= metadata.getColumnCount(); i++) {
                    row.put(
                            metadata.getColumnLabel(i).toLowerCase(Locale.ROOT),
                            result.getObject(i));
                }
                rows.add(row);
            }
            return rows;
        }
    }

    public static Map<String, Object> one(Connection connection, String sql, Object... values)
            throws SQLException {
        var rows = rows(connection, sql, values);
        if (rows.isEmpty()) {
            return null;
        }
        return rows.getFirst();
    }

    public static long number(Connection connection, String sql, Object... values)
            throws SQLException {
        try (var statement = prepare(connection, sql, values);
                var result = statement.executeQuery()) {
            return result.next() ? result.getLong(1) : 0;
        }
    }

    public static String marks(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    public static String encode(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (IOException e) {
            throw new IllegalArgumentException("JSON serialization failed", e);
        }
    }

    public static <T> T decode(String value, TypeReference<T> type) {
        try {
            return JSON.readValue(value, type);
        } catch (IOException e) {
            throw new IllegalArgumentException("Stored JSON could not be read", e);
        }
    }

    public static String hash(String value) {
        return HexFormat.of().formatHex(sha256().digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    public static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Map<String, Object> object(Object... keysAndValues) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            values.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return values;
    }

    public static long id(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    public static String str(Map<String, Object> row, String key) {
        return (String) row.get(key);
    }

    public static Double decimal(Map<String, Object> row, String key) {
        if (row == null || !(row.get(key) instanceof Number value)) {
            return null;
        }
        return value.doubleValue();
    }

    public String ignore() {
        if (config.mysql) {
            return "INSERT IGNORE";
        }
        return "INSERT OR IGNORE";
    }

    @Override
    public void close() {
        pool.close();
    }
}
