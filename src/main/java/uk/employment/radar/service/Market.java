package uk.employment.radar.service;

import com.fasterxml.jackson.core.type.TypeReference;
import uk.employment.radar.model.Db;
import uk.employment.radar.model.Text;

import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static uk.employment.radar.model.Db.*;

public final class Market {
    public static final int DEFAULT_THRESHOLD = 54_700;
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};
    private final Db db;

    public Market(Db db) {
        this.db = db;
    }

    public record Filter(
            String date,
            String start,
            boolean exact,
            String scope,
            String query,
            List<String> towns,
            List<String> counties,
            List<String> sics,
            boolean multi,
            int limit,
            int page) {
        public static Filter defaults(String day) {
            return new Filter(
                    day, null, false, "a", "", List.of(), List.of(), List.of(), false, 25, 1);
        }

        public boolean filtered() {
            return !query.isEmpty() || !towns.isEmpty() || !counties.isEmpty() || !sics.isEmpty();
        }
    }

    public record View(String day, Map<String, Object> snapshot, boolean indexed) {
        public boolean available() {
            return snapshot != null;
        }

        public String sourceDay() {
            return str(snapshot, "published_on");
        }
    }

    public record Scope(String sql, List<Object> args) {
        List<Object> paramsList(Object... suffix) {
            var result = new ArrayList<>(args);
            result.addAll(Arrays.asList(suffix));
            return result;
        }

        Object[] params(Object... suffix) {
            return paramsList(suffix).toArray();
        }
    }

    public View view(Connection c, Filter filter) throws SQLException {
        String day = filter.date == null ? db.config.today().toString() : filter.date;
        var found =
                one(
                        c,
                        """
                SELECT s.*,f.url AS source_url,f.sha256,f.fetched_at FROM sponsor_snapshots s JOIN source_files f ON f.id=s.file_id
                WHERE s.valid=1 AND s.published_on %s ? ORDER BY s.published_on DESC,s.file_id DESC LIMIT 1
                """
                                .formatted(filter.exact ? "=" : "<="),
                        day);
        boolean indexed = false;
        if (found != null) {
            var current =
                    one(
                            c,
                            "SELECT setting_value FROM system_settings WHERE setting_key='market.index'");
            if (current != null) {
                String stamp = str(current, "setting_value");
                indexed =
                        stamp.endsWith("/" + id(found, "file_id"))
                                && day.compareTo(stamp.substring(0, 10)) >= 0;
            }
        }
        return new View(day, found, indexed);
    }

    public static Map<String, Object> empty(View view) {
        return object("available", false, "asOf", view.day, "message", "No Data for this date.");
    }

    private static final String AS_OF =
            """
            SELECT o.id,o.name,o.search_name,o.first_seen,o.town,o.county,o.town_key,o.county_key,
                r.start_on,r.a_worker,r.skilled_worker,r.ratings,r.routes,
                im.company_number,im.method,im.confidence,p.company_name,p.company_status,p.sic,p.sic_title,
                p.start_on AS profile_on,p.file_id,p.accounts_due,p.confirmation_due
            FROM sponsor_roster r JOIN organisations o ON o.id=r.org_id
            LEFT JOIN company_identity_matches im ON im.org_id=o.id AND im.start_on<=? AND (im.end_on IS NULL OR im.end_on>?)
            LEFT JOIN company_profile_history p ON p.company_number=im.company_number AND p.start_on<=? AND (p.end_on IS NULL OR p.end_on>?)
            WHERE r.start_on<=? AND (r.end_on IS NULL OR r.end_on>?)
            """;

    public static void rebuildIndex(Connection c, View view) throws SQLException {
        String asOf = view.day;
        if (view.indexed) return;
        update(c, "DELETE FROM market_index");
        update(c, "INSERT INTO market_index " + AS_OF, asOf, asOf, asOf, asOf, asOf, asOf);
        update(c, "DELETE FROM system_settings WHERE setting_key='market.index'");
        String earliest = view.sourceDay();
        for (String table : List.of("company_identity_matches", "company_profile_history")) {
            var bound =
                    one(
                            c,
                            "SELECT MAX(start_on) AS latest FROM " + table + " WHERE start_on<=?",
                            asOf);
            String last = str(bound, "latest");
            if (last != null && last.compareTo(earliest) > 0) earliest = last;
        }
        update(
                c,
                "INSERT INTO system_settings VALUES ('market.index',?,?)",
                earliest + "/" + id(view.snapshot, "file_id"),
                now());
    }

    public static Scope scope(View view, Filter filter) {
        String asOf = view.day;
        StringBuilder sql =
                new StringBuilder(
                        view.indexed
                                ? " FROM market_index o WHERE 1=1 "
                                : " FROM (" + AS_OF + ") o WHERE 1=1 ");
        List<Object> args = new ArrayList<>();
        if (!view.indexed) args.addAll(List.of(asOf, asOf, asOf, asOf, asOf, asOf));
        if (filter.scope.equals("a")) sql.append(" AND o.a_worker=1");
        if (filter.scope.equals("skilled")) sql.append(" AND o.skilled_worker=1");
        if (!filter.query.isBlank()) {
            sql.append(" AND (o.search_name LIKE ? OR o.company_number=?)");
            args.add("%" + Text.norm(filter.query) + "%");
            args.add(filter.query.strip().toUpperCase(Locale.ROOT));
        }
        selection(
                sql,
                args,
                filter.towns.contains("unknown")
                        ? "COALESCE(NULLIF(o.town_key,''),'unknown')"
                        : "o.town_key",
                filter.towns);
        selection(
                sql,
                args,
                filter.counties.contains("unknown")
                        ? "COALESCE(NULLIF(o.county_key,''),'unknown')"
                        : "o.county_key",
                filter.counties);
        if (filter.multi && !filter.sics.isEmpty()) {
            var sics = filter.sics.stream().filter(s -> !s.equals("Unknown")).toList();
            sql.append(" AND (");
            if (!sics.isEmpty()) {
                sql.append(
                        "EXISTS (SELECT 1 FROM company_sic_history fs"
                                + " WHERE fs.company_number=o.company_number AND fs.profile_on=o.profile_on"
                                + " AND fs.sic IN ("
                                + marks(sics.size())
                                + "))");
                args.addAll(sics);
            }
            if (filter.sics.contains("Unknown")) {
                if (!sics.isEmpty()) sql.append(" OR ");
                sql.append("COALESCE(o.sic,'')=''");
            }
            sql.append(')');
        } else {
            selection(
                    sql,
                    args,
                    filter.sics.contains("Unknown")
                            ? "COALESCE(NULLIF(o.sic,''),'Unknown')"
                            : "o.sic",
                    filter.sics);
        }
        return new Scope(sql.toString(), args);
    }

    private static void selection(
            StringBuilder sql, List<Object> args, String field, List<String> values) {
        if (values.isEmpty()) return;
        sql.append(" AND ").append(field).append(" IN (").append(marks(values.size())).append(")");
        args.addAll(values);
    }

    static String rollupDay(Connection c, View view, Filter filter) throws SQLException {
        if (!view.available() || !filter.scope.equals("a") || filter.filtered()) return null;
        var row =
                one(
                        c,
                        """
            SELECT d.observed_on FROM daily_market_metrics d
            WHERE d.snapshot_file_id=? AND d.observed_on<=? AND NOT EXISTS (
                SELECT 1 FROM system_settings s WHERE s.setting_key='market.dirty' AND s.updated_at>=d.calculated_at)
            ORDER BY d.observed_on DESC LIMIT 1
            """,
                        id(view.snapshot, "file_id"),
                        view.day);
        if (row == null) {
            return null;
        }
        return str(row, "observed_on");
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> summary(Connection c, View view, Filter filter) throws SQLException {
        String day = rollupDay(c, view, filter);
        if (view.day.equals(day)) {
            var row = one(c, "SELECT payload FROM daily_market_metrics WHERE observed_on=?", day);
            if (row != null) {
                return (Map<String, Object>) decode(str(row, "payload"), OBJECT).get("overview");
            }
        }
        return overview(c, view, filter);
    }

    public List<Map<String, Object>> places(
            Connection c, View view, Filter filter, String dimension, int limit)
            throws SQLException {
        String day = rollupDay(c, view, filter);
        if (day == null) return geo(c, view, filter, dimension, limit);
        return rows(
                c,
                "SELECT place_key AS place,label,population,additions,exits,payload FROM geographic_metrics "
                        + "WHERE observed_on=? AND dimension_key=? ORDER BY population DESC,place_key LIMIT ?",
                day,
                dimension,
                limit);
    }

    public List<Map<String, Object>> sectors(Connection c, View view, Filter filter, int limit)
            throws SQLException {
        String day = rollupDay(c, view, filter);
        if (day == null || filter.multi) return industry(c, view, filter, limit);
        return rows(
                c,
                "SELECT sic AS code,title AS label,population,matched,additions,exits FROM industry_metrics "
                        + "WHERE observed_on=? ORDER BY population DESC,sic LIMIT ?",
                day,
                limit);
    }

    public Map<String, Object> overview(Connection c, View view, Filter filter)
            throws SQLException {
        if (!view.available()) return empty(view);
        Scope cohort = scope(view, filter);
        var matches =
                one(
                        c,
                        """
                SELECT COUNT(*) AS cohort,COUNT(o.company_number) AS matched,
                COUNT(DISTINCT o.company_number) AS legal_entities,
                SUM(CASE WHEN o.method IN ('REVIEW','CONFLICT') THEN 1 ELSE 0 END) AS review,
                SUM(CASE WHEN o.method='CONFLICT' THEN 1 ELSE 0 END) AS conflicting
                """
                                + cohort.sql,
                        cohort.params());
        var coverage = coverage(c, cohort, view.day);
        var counts =
                one(
                        c,
                        """
                SELECT
                 COUNT(CASE WHEN event_type IN ('ENTRY','REENTRY') THEN 1 END) AS additions,
                 COUNT(CASE WHEN event_type='EXIT' THEN 1 END) AS exits,
                 COUNT(CASE WHEN event_type IN ('A_TO_B','B_TO_A','RATING_CHANGED') THEN 1 END) AS rating_changes
                FROM sponsor_status_history WHERE file_id=?
                """,
                        id(view.snapshot, "file_id"));
        if (id(view.snapshot, "first_snapshot") == 1) counts.replaceAll((k, v) -> null);
        return object(
                "available",
                true,
                "asOf",
                view.day,
                "snapshot",
                snapshot(view.snapshot),
                "matching",
                matches,
                "coverage",
                coverage,
                "changes",
                counts);
    }

    public static Map<String, Object> snapshot(Map<String, Object> row) {
        var copy = new LinkedHashMap<>(row);
        for (String key : List.of("rating_counts", "route_counts", "missing_fields")) {
            String text = str(row, key);
            if (text != null) copy.put(key, decode(text, OBJECT));
        }
        return copy;
    }

    private static final String FINANCE =
            "(m.revenue IS NOT NULL OR m.net_profit IS NOT NULL OR m.assets IS NOT NULL"
                    + " OR m.cash IS NOT NULL OR m.net_assets IS NOT NULL OR m.equity IS NOT NULL"
                    + " OR m.liabilities IS NOT NULL OR m.current_assets IS NOT NULL"
                    + " OR m.fixed_assets IS NOT NULL OR m.gross_profit IS NOT NULL"
                    + " OR m.operating_profit IS NOT NULL OR m.pre_tax_profit IS NOT NULL"
                    + " OR m.current_liabilities IS NOT NULL OR m.noncurrent_liabilities IS NOT NULL)";
    private static final String COVERAGE_CTE =
            """
            WITH documents AS (
              SELECT DISTINCT f.company_number FROM financial_reports f JOIN source_files ff ON ff.id=f.file_id
              WHERE f.available_on<=? AND ff.status='PROCESSED'
            ), disclosed AS (
              SELECT f.company_number,MAX(CASE WHEN %s THEN 1 ELSE 0 END) AS financial,
              MAX(CASE WHEN m.employees IS NOT NULL THEN 1 ELSE 0 END) AS employees,
              MAX(CASE WHEN s.average_wage IS NOT NULL AND f.period_end>=? THEN 1 ELSE 0 END) AS wages
              FROM financial_reports f JOIN source_files ff ON ff.id=f.file_id
              JOIN financial_metrics m ON m.report_id=f.id LEFT JOIN salary_metrics s ON s.report_id=f.id
              WHERE f.available_on<=? AND ff.status='PROCESSED' GROUP BY f.company_number
            )
            """
                    .formatted(FINANCE);

    public Map<String, Object> coverage(Connection c, Scope cohort, String day)
            throws SQLException {
        var params =
                new ArrayList<Object>(
                        List.of(day, LocalDate.parse(day).minusYears(3).toString(), day));
        params.addAll(cohort.args);
        return one(
                c,
                COVERAGE_CTE
                        + """
                SELECT COUNT(CASE WHEN o.company_number IN (SELECT company_number FROM documents) THEN 1 END) AS reporting,
                 COUNT(CASE WHEN o.company_number IN (SELECT company_number FROM disclosed WHERE financial=1) THEN 1 END) AS financial,
                 COUNT(CASE WHEN o.company_number IN (SELECT company_number FROM disclosed WHERE employees=1) THEN 1 END) AS employees,
                 COUNT(CASE WHEN o.company_number IN (SELECT company_number FROM disclosed WHERE wages=1) THEN 1 END) AS wages
                """
                        + cohort.sql,
                params.toArray());
    }

    public List<Map<String, Object>> timeline(Connection c, Filter filter) throws SQLException {
        String until = filter.date == null ? db.config.today().toString() : filter.date;
        String from = filter.start == null ? "2013-01-01" : filter.start;
        return rows(
                        c,
                        """
                WITH dates AS (
                  SELECT s.* FROM sponsor_snapshots s WHERE s.valid=1 AND s.published_on BETWEEN ? AND ?
                  ORDER BY s.published_on DESC LIMIT 1500
                ), events AS (
                  SELECT h.file_id,
                   SUM(CASE WHEN h.event_type IN ('ENTRY','REENTRY') THEN 1 ELSE 0 END) AS additions,
                   SUM(CASE WHEN h.event_type='EXIT' THEN 1 ELSE 0 END) AS exits,
                   SUM(CASE WHEN h.event_type='A_TO_B' THEN 1 ELSE 0 END) AS a_to_b,
                   SUM(CASE WHEN h.event_type='B_TO_A' THEN 1 ELSE 0 END) AS b_to_a
                  FROM sponsor_status_history h JOIN dates d ON d.file_id=h.file_id GROUP BY h.file_id
                )
                SELECT d.published_on AS day,d.roster_count AS population,d.skilled_count AS skilled,
                 d.a_skilled_count AS a_skilled,d.rating_counts,
                 CASE WHEN d.first_snapshot=1 THEN NULL ELSE COALESCE(e.additions,0) END AS additions,
                 CASE WHEN d.first_snapshot=1 THEN NULL ELSE COALESCE(e.exits,0) END AS exits,
                 CASE WHEN d.first_snapshot=1 THEN NULL ELSE COALESCE(e.a_to_b,0) END AS a_to_b,
                 CASE WHEN d.first_snapshot=1 THEN NULL ELSE COALESCE(e.b_to_a,0) END AS b_to_a,
                 CASE WHEN d.first_snapshot=1 OR p.file_id IS NULL THEN NULL ELSE d.roster_count-p.roster_count END AS net
                FROM dates d LEFT JOIN events e ON e.file_id=d.file_id
                LEFT JOIN sponsor_snapshots p ON p.file_id=d.previous_file_id AND p.valid=1 ORDER BY d.published_on
                """,
                        from,
                        until)
                .stream()
                .map(
                        row -> {
                            row.put("rating_counts", decode(str(row, "rating_counts"), OBJECT));
                            return row;
                        })
                .toList();
    }

    public List<Map<String, Object>> dates(Connection c) throws SQLException {
        return rows(
                c,
                "SELECT published_on AS day,file_id FROM sponsor_snapshots WHERE valid=1 ORDER BY published_on");
    }

    private static final String ORG_FIELDS =
            """
            o.id,o.name,o.town,o.county,o.first_seen,o.skilled_worker,o.a_worker,o.ratings,o.routes,
            o.company_number,o.method AS match_method,o.confidence,o.company_name,o.company_status,o.sic,o.sic_title
            """;

    public Map<String, Object> companies(
            Connection c,
            View view,
            Filter filter,
            String viewer,
            boolean watchOnly,
            boolean review)
            throws SQLException {
        if (!view.available()) return empty(view);
        Scope cohort = scope(view, filter);
        if (review) {
            cohort = new Scope(cohort.sql + " AND o.method IN ('REVIEW','CONFLICT')", cohort.args);
        }
        if (watchOnly) {
            if (viewer == null) {
                return object(
                        "available", true, "total", 0, "rows", List.of(), "page", filter.page);
            }
            cohort =
                    new Scope(
                            cohort.sql
                                    + " AND EXISTS (SELECT 1 FROM watchlists watch WHERE watch.org_id=o.id AND watch.viewer_hash=?)",
                            cohort.paramsList(viewer));
        }
        String ordering =
                db.config.mysql && (filter.filtered() || review || watchOnly || filter.page > 10)
                        ? "CONCAT(o.search_name,'')"
                        : "o.search_name";
        var matches =
                rows(
                        c,
                        "SELECT "
                                + ORG_FIELDS
                                + cohort.sql
                                + " ORDER BY "
                                + ordering
                                + ",o.id LIMIT ? OFFSET ?",
                        cohort.params(filter.limit, (long) (filter.page - 1) * filter.limit));
        long total =
                !filter.filtered() && !review && !watchOnly
                        ? id(
                                view.snapshot,
                                switch (filter.scope) {
                                    case "all" -> "roster_count";
                                    case "skilled" -> "skilled_count";
                                    default -> "a_skilled_count";
                                })
                        : number(c, "SELECT COUNT(*) " + cohort.sql, cohort.params());
        return object(
                "available",
                true,
                "asOf",
                view.day,
                "snapshotOn",
                view.sourceDay(),
                "total",
                total,
                "page",
                filter.page,
                "rows",
                matches,
                "limit",
                filter.limit);
    }

    public Map<String, Object> options(Connection c, View view) throws SQLException {
        if (!view.available()) return empty(view);
        var group = Filter.defaults(view.day);
        String day = rollupDay(c, view, group);
        return object(
                "available",
                true,
                "town",
                day == null
                        ? geo(c, view, group, "town", 15000)
                        : rows(
                                c,
                                "SELECT place_key AS place,label,population"
                                        + " FROM geographic_metrics WHERE observed_on=?"
                                        + " AND dimension_key='town' ORDER BY population DESC",
                                day),
                "county",
                day == null
                        ? geo(c, view, group, "county", 7500)
                        : rows(
                                c,
                                "SELECT place_key AS place,label,population"
                                        + " FROM geographic_metrics WHERE observed_on=?"
                                        + " AND dimension_key='county' ORDER BY population DESC",
                                day),
                "industry",
                sectors(c, view, group, 1500),
                "currencies",
                rows(
                        c,
                        "SELECT DISTINCT currency AS label FROM financial_reports WHERE available_on<=? ORDER BY currency",
                        view.day));
    }

    public List<Map<String, Object>> geo(
            Connection c, View view, Filter filter, String field, int limit) throws SQLException {
        var cohort = scope(view, filter);
        String dimension = field.equals("county") ? "county" : "town";
        String name = "o." + dimension, key = name + "_key";
        if (db.config.mysql && !filter.filtered()) key = "CONCAT(" + key + ",'')";
        var params = cohort.params(view.sourceDay(), limit);
        // Group case variants by place key and keep the official spelling for labels.
        String sql =
                """
                WITH locations AS (SELECT %s AS place,MIN(NULLIF(%s,'')) AS label,COUNT(*) AS population,
                   COUNT(o.company_number) AS matched,COUNT(DISTINCT o.company_number) AS legal_entities
                   %s GROUP BY %s), events AS (
                  SELECT %s AS place,
                   COUNT(CASE WHEN h.event_type IN ('ENTRY','REENTRY') THEN 1 END) AS additions,
                   COUNT(CASE WHEN h.event_type='EXIT' THEN 1 END) AS exits
                  FROM sponsor_status_history h JOIN sponsor_snapshots v ON v.file_id=h.file_id
                  JOIN organisations origin ON h.org_id=origin.id
                  WHERE v.valid=1 AND h.event_on=? GROUP BY %s
                )
                SELECT locations.*,events.additions,events.exits FROM locations LEFT JOIN events ON events.place=locations.place
                ORDER BY population DESC,place LIMIT ?
                """
                        .formatted(
                                key,
                                name,
                                cohort.sql,
                                key,
                                "origin." + dimension + "_key",
                                "origin." + dimension + "_key");
        var rows = rows(c, sql, params);
        for (var r : rows) {
            if (str(r, "place").isEmpty()) r.put("place", "unknown");
            if (r.get("label") == null) r.put("label", "Unknown");
        }
        return rows;
    }

    public List<Map<String, Object>> industry(Connection c, View view, Filter filter, int limit)
            throws SQLException {
        var cohort = scope(view, filter);
        if (!filter.multi) {
            return rows(
                    c,
                    """
                SELECT COALESCE(NULLIF(o.sic,''),'Unknown') AS code,
                 COALESCE(MIN(CASE WHEN o.sic<>'' THEN o.sic_title END),'Unknown') AS label,
                 COUNT(*) AS population,COUNT(o.company_number) AS matched
                """
                            + cohort.sql
                            + " GROUP BY COALESCE(NULLIF(o.sic,''),'Unknown') ORDER BY population DESC,code LIMIT ?",
                    cohort.params(limit));
        }
        String sql =
                cohort.sql.replace(
                        "WHERE 1=1",
                        "LEFT JOIN company_sic_history sc "
                                + (db.config.mysql && !filter.filtered()
                                        ? "IGNORE INDEX (PRIMARY) "
                                        : "")
                                + "ON sc.company_number=o.company_number AND sc.profile_on=o.profile_on\nWHERE 1=1");
        List<Object> values = new ArrayList<>(cohort.args);
        StringBuilder selected = new StringBuilder(sql);
        selection(selected, values, "COALESCE(sc.sic,'Unknown')", filter.sics);
        values.add(limit);
        return rows(
                c,
                """
                SELECT COALESCE(sc.sic,'Unknown') AS code,COALESCE(MIN(sc.sic_title),'Unknown') AS label,
                 COUNT(*) AS population,COUNT(o.company_number) AS matched
                """
                        + selected
                        + " GROUP BY COALESCE(sc.sic,'Unknown') ORDER BY population DESC,code LIMIT ?",
                values.toArray());
    }

    public List<Map<String, Object>> cross(Connection c, View view, Filter filter)
            throws SQLException {
        var cohort = scope(view, filter);
        String sql = cohort.sql;
        String code = "COALESCE(NULLIF(o.sic,''),'Unknown')";
        if (filter.multi) {
            sql =
                    sql.replace(
                            "WHERE 1=1",
                            "LEFT JOIN company_sic_history sc "
                                    + (db.config.mysql && !filter.filtered()
                                            ? "IGNORE INDEX (PRIMARY) "
                                            : "")
                                    + "ON sc.company_number=o.company_number AND sc.profile_on=o.profile_on\nWHERE 1=1");
            code = "COALESCE(sc.sic,'Unknown')";
        }
        var parameters = new ArrayList<Object>(cohort.args);
        if (filter.multi) {
            var expanded = new StringBuilder(sql);
            selection(expanded, parameters, code, filter.sics);
            sql = expanded.toString();
        }
        return rows(
                c,
                ("SELECT %s AS code,COALESCE(NULLIF(o.county_key,''),'unknown') AS place,"
                                + "COALESCE(MIN(NULLIF(o.county,'')),'Unknown') AS label,COUNT(*) AS population "
                                + sql
                                + " GROUP BY %s,COALESCE(NULLIF(o.county_key,''),'unknown') ORDER BY population DESC,code,place LIMIT 450")
                        .formatted(code, code),
                parameters.toArray());
    }

    public Map<String, Object> changes(Connection c, View view, Filter filter) throws SQLException {
        if (!view.available()) return empty(view);
        var args =
                new ArrayList<Object>(
                        List.of(
                                filter.start == null
                                        ? LocalDate.parse(view.day).minusDays(90).toString()
                                        : filter.start,
                                view.day));
        StringBuilder from =
                new StringBuilder(
                        """
                FROM sponsor_status_history e JOIN organisations o ON e.org_id=o.id
                JOIN sponsor_snapshots s ON s.file_id=e.file_id AND s.valid=1
                LEFT JOIN company_identity_matches im ON im.org_id=o.id AND im.start_on<=e.event_on AND (im.end_on IS NULL OR im.end_on>e.event_on)
                LEFT JOIN company_profile_history p ON p.company_number=im.company_number AND p.start_on<=e.event_on AND (p.end_on IS NULL OR p.end_on>e.event_on)
                WHERE e.event_on BETWEEN ? AND ?
                """);
        selection(from, args, "COALESCE(NULLIF(o.town_key,''),'unknown')", filter.towns);
        selection(from, args, "COALESCE(NULLIF(o.county_key,''),'unknown')", filter.counties);
        selection(from, args, "COALESCE(NULLIF(p.sic,''),'Unknown')", filter.sics);
        if (!filter.query.isBlank()) {
            from.append(" AND o.search_name LIKE ?");
            args.add("%" + Text.norm(filter.query) + "%");
        }
        var history =
                rows(
                        c,
                        "SELECT e.event_on AS day,e.event_type,COUNT(*) AS value "
                                + from
                                + " GROUP BY e.event_on,e.event_type ORDER BY e.event_on,e.event_type",
                        args.toArray());
        var distribution =
                rows(
                        c,
                        "SELECT e.event_type,COUNT(*) AS value "
                                + from
                                + " GROUP BY e.event_type ORDER BY value DESC",
                        args.toArray());
        var transition =
                rows(
                        c,
                        "SELECT e.event_type,MIN(e.before_json) AS before_json,MIN(e.after_json) AS after_json,COUNT(*) AS value "
                                + from
                                + " GROUP BY e.event_type ORDER BY e.event_type",
                        args.toArray());
        var geography =
                rows(
                        c,
                        "SELECT COALESCE(NULLIF(o.county_key,''),'unknown') AS place,COALESCE(MIN(NULLIF(o.county,'')),'Unknown') AS label,e.event_on AS day,COUNT(*) AS value "
                                + from
                                + " AND e.event_type IN ('ENTRY','REENTRY','EXIT') GROUP BY COALESCE(NULLIF(o.county_key,''),'unknown'),e.event_on ORDER BY value DESC LIMIT 350",
                        args.toArray());
        long total = number(c, "SELECT COUNT(*) " + from, args.toArray());
        args.add(filter.limit);
        args.add((long) (filter.page - 1) * filter.limit);
        var events =
                rows(
                        c,
                        "SELECT e.*,o.name,p.sic "
                                + from
                                + " ORDER BY e.event_on DESC,e.id DESC LIMIT ? OFFSET ?",
                        args.toArray());
        String difference =
                db.config.mysql
                        ? "DATEDIFF(?,o.first_seen)"
                        : "CAST(julianday(?)-julianday(o.first_seen) AS INTEGER)";
        String tenure =
                "CASE WHEN "
                        + difference
                        + "<30 THEN 'Under 30 days' WHEN "
                        + difference
                        + "<180 THEN '30–179 days' WHEN "
                        + difference
                        + "<365 THEN '180–364 days' ELSE '365+ days' END";
        var cohort = scope(view, filter);
        List<Object> tenureArgs = new ArrayList<>(List.of(view.day, view.day, view.day));
        tenureArgs.addAll(cohort.args);
        var survival =
                id(view.snapshot, "first_snapshot") == 1
                        ? List.of()
                        : rows(
                                c,
                                "SELECT "
                                        + tenure
                                        + " AS band,COUNT(*) AS value "
                                        + cohort.sql
                                        + " GROUP BY band",
                                tenureArgs.toArray());
        return object(
                "available",
                true,
                "events",
                events,
                "history",
                history,
                "distribution",
                distribution,
                "transitions",
                transition,
                "ratings",
                decode(str(view.snapshot, "rating_counts"), OBJECT),
                "routes",
                decode(str(view.snapshot, "route_counts"), OBJECT),
                "geography",
                geography,
                "tenure",
                survival,
                "baseline",
                id(view.snapshot, "first_snapshot") == 1,
                "total",
                total,
                "page",
                filter.page,
                "limit",
                filter.limit);
    }

    public Map<String, Object> company(Connection c, View view, long id) throws SQLException {
        String d = view.day;
        if (!view.available()) return empty(view);
        var org = one(c, "SELECT * FROM organisations WHERE id=? AND first_seen<=?", id, d);
        if (org == null) return null;
        var roster =
                one(
                        c,
                        "SELECT * FROM sponsor_roster WHERE org_id=? AND start_on<=? AND (end_on IS NULL OR end_on>?)",
                        id,
                        d,
                        d);
        var match =
                one(
                        c,
                        "SELECT * FROM company_identity_matches WHERE org_id=? AND start_on<=? AND (end_on IS NULL OR end_on>?)",
                        id,
                        d,
                        d);
        String number = match == null ? null : str(match, "company_number");
        var profile =
                number == null
                        ? null
                        : one(
                                c,
                                """
                SELECT p.*,f.url AS source_url,f.published_on FROM company_profile_history p JOIN source_files f ON f.id=p.file_id
                WHERE p.company_number=? AND p.start_on<=? AND (p.end_on IS NULL OR p.end_on>?) LIMIT 1
                """,
                                number,
                                d,
                                d);
        var accounts =
                number == null
                        ? List.<Map<String, Object>>of()
                        : rows(
                                c,
                                """
                SELECT f.*,p.url AS source_url,p.sha256 AS archive_sha,m.*,s.average_wage FROM financial_reports f
                JOIN source_files p ON p.id=f.file_id JOIN financial_metrics m ON m.report_id=f.id
                LEFT JOIN salary_metrics s ON s.report_id=f.id WHERE f.company_number=? AND f.available_on<=? AND p.status='PROCESSED'
                ORDER BY f.period_end DESC,f.available_on DESC,f.id DESC LIMIT 80
                """,
                                number,
                                d);
        var events =
                rows(
                        c,
                        """
                SELECT h.*,p.url AS source_url FROM sponsor_status_history h
                JOIN sponsor_snapshots s ON s.file_id=h.file_id AND s.valid=1 JOIN source_files p ON p.id=h.file_id
                WHERE h.org_id=? AND h.event_on<=? ORDER BY h.event_on DESC,h.id DESC LIMIT 200
                """,
                        id,
                        d);
        var identity =
                rows(
                        c,
                        "SELECT * FROM identity_events WHERE org_id=? AND event_on<=? ORDER BY event_on DESC,id DESC LIMIT 150",
                        id,
                        d);
        var risks =
                rows(
                        c,
                        """
                SELECT * FROM risk_events WHERE org_id=? AND opened_on<=? ORDER BY opened_on DESC,id DESC LIMIT 150
                """,
                        id,
                        d);
        var scores =
                rows(
                        c,
                        "SELECT * FROM employer_score_history WHERE org_id=? AND observed_on<=? ORDER BY observed_on DESC LIMIT 366",
                        id,
                        d);
        var scoreDay =
                one(
                        c,
                        "SELECT MAX(observed_on) AS day FROM daily_market_metrics WHERE observed_on<=?",
                        d);
        var sponsor =
                rows(
                        c,
                        "SELECT rating,route_name,start_on,end_on FROM sponsor_records"
                                + " WHERE org_id=? AND start_on<=? ORDER BY start_on DESC,route_name",
                        id,
                        d);
        for (var r : risks) {
            if (r.get("closed_on") != null && str(r, "closed_on").compareTo(d) > 0) {
                r.put("closed_on", null);
            }
        }
        for (var r : sponsor) {
            if (r.get("end_on") != null && str(r, "end_on").compareTo(d) > 0) r.put("end_on", null);
        }
        for (var r : Arrays.asList(roster, match, profile)) if (r != null) r.remove("end_on");
        Map<String, Object> peers = null;
        if (profile != null && str(profile, "sic") != null && !str(profile, "sic").isEmpty()) {
            peers =
                    one(
                            c,
                            "SELECT * FROM industry_metrics WHERE sic=? AND observed_on<=? ORDER BY observed_on DESC LIMIT 1",
                            str(profile, "sic"),
                            d);
        }
        return object(
                "available",
                true,
                "asOf",
                d,
                "registerSource",
                object("url", view.snapshot.get("source_url"), "published_on", view.sourceDay()),
                "organisation",
                org,
                "sponsor",
                roster,
                "match",
                match,
                "profile",
                profile,
                "accounts",
                accounts,
                "events",
                events,
                "identityEvents",
                identity,
                "risks",
                risks,
                "scores",
                scores,
                "scoreDate",
                scoreDay.get("day"),
                "routes",
                sponsor,
                "peers",
                peers);
    }

    public Map<String, Object> quality(Connection c, View view) throws SQLException {
        var sources =
                rows(
                        c,
                        """
                SELECT d.*,r.status AS last_status,r.started_at AS checked_at,r.detail AS last_detail,r.stage,r.bytes_done,r.bytes_total,
                 r.records_count AS parsed_rows, f.url AS file_url,f.published_on,f.fetched_at,f.file_bytes,f.sha256,
                 f.status AS file_status,f.records_count,
                 (SELECT MAX(s.finished_at) FROM data_sync_runs s WHERE s.source_id=d.id AND s.status IN ('UPDATED','NO_DATA_CHANGE','NO_NEW_VERSION')) AS last_success
                FROM data_sources d
                LEFT JOIN data_sync_runs r ON r.id=(SELECT MAX(rl.id) FROM data_sync_runs rl WHERE rl.source_id=d.id)
                LEFT JOIN source_files f ON f.id=(SELECT q.id FROM source_files q WHERE q.source_id=d.id AND q.status IN ('ARCHIVED','PROCESSED')
                   ORDER BY q.published_on DESC,q.id DESC LIMIT 1)
                ORDER BY CASE d.id WHEN 'sponsor' THEN 0 WHEN 'basic' THEN 1 WHEN 'accounts' THEN 2 WHEN 'monthly' THEN 3 ELSE 4 END
                """);
        var runs = rows(c, "SELECT * FROM data_sync_runs ORDER BY id DESC LIMIT 140");
        var start = LocalDate.parse(view.day).minusDays(365).toString();
        String day = db.config.mysql ? "SUBSTRING(started_at,1,10)" : "substr(started_at,1,10)";
        var trend =
                rows(
                        c,
                        "SELECT "
                                + day
                                + " AS day,source_id,COUNT(*) AS total,COUNT(CASE WHEN status='FAILED' THEN 1 END) AS failures "
                                + "FROM data_sync_runs WHERE started_at>=? AND status<>'RUNNING' GROUP BY "
                                + day
                                + ",source_id ORDER BY day,source_id",
                        start);
        var files =
                rows(
                        c,
                        """
                SELECT id,source_id,version_key,url,published_on,fetched_at,file_bytes,sha256,status,records_count,detail,
                  CASE WHEN archive_path='' THEN 0 ELSE 1 END AS retained
                FROM source_files ORDER BY id DESC LIMIT 90
                """);
        var dq =
                rows(
                        c,
                        "SELECT * FROM data_quality_metrics WHERE measured_on>=? ORDER BY measured_on,metric_key",
                        start);
        var gaps =
                one(
                        c,
                        "SELECT setting_value FROM system_settings WHERE setting_key='accounts.gaps'");
        var basic =
                one(
                        c,
                        "SELECT setting_value FROM system_settings WHERE setting_key='identity.basic_rows'");
        long count = number(c, "SELECT COUNT(*) FROM sponsor_snapshots WHERE valid=1");
        long errors = number(c, "SELECT COUNT(*) FROM data_sync_runs WHERE status='FAILED'");
        var total =
                one(
                        c,
                        "SELECT COUNT(*) AS files,SUM(file_bytes) AS bytes FROM source_files WHERE archive_path<>''");
        return object(
                "available",
                view.available(),
                "storage",
                StorageMonitor.history(c, db.config.today()),
                "demandMonths",
                rows(c, "SELECT * FROM demand_monthly ORDER BY month_key DESC,kind,sector LIMIT 360"),
                "sources",
                sources,
                "runs",
                runs,
                "files",
                files,
                "historical",
                trend,
                "quality",
                dq,
                "gaps",
                gaps == null ? "[]" : str(gaps, "setting_value"),
                "stats",
                total,
                "snapshotCount",
                count,
                "failedRuns",
                errors,
                "basicRows",
                basic == null ? null : str(basic, "setting_value"),
                "coverage",
                view.available() ? summary(c, view, Filter.defaults(view.day)) : null);
    }

    public List<Map<String, Object>> rollups(
            Connection c, String table, String from, String through, String dimension)
            throws SQLException {
        boolean geo = table.equals("geographic_metrics");
        if (!geo && !table.equals("industry_metrics")) {
            throw new IllegalArgumentException("Unknown series");
        }
        String category = geo ? "place_key" : "sic";
        String label = geo ? "label" : "title";
        return rows(
                c,
                """
                WITH top_places AS (
                  SELECT DISTINCT %1$s FROM (SELECT %1$s,population FROM %2$s WHERE observed_on BETWEEN ? AND ? %4$s
                   ORDER BY population DESC,%1$s LIMIT 175) labels LIMIT 20
                )
                SELECT observed_on AS day,%1$s AS code,%3$s AS label,population,additions,exits FROM %2$s
                WHERE observed_on BETWEEN ? AND ? %4$s AND %1$s IN (SELECT %1$s FROM top_places) ORDER BY observed_on,population DESC
                """
                        .formatted(category, table, label, geo ? "AND dimension_key=?" : ""),
                geo
                        ? new Object[] {from, through, dimension, from, through, dimension}
                        : new Object[] {from, through, from, through});
    }

    public List<Map<String, Object>> riskHistory(Connection c, View view, Filter filter)
            throws SQLException {
        String min =
                filter.start == null
                        ? LocalDate.parse(view.day).minusDays(365).toString()
                        : filter.start;
        return rows(
                c,
                """
                WITH dates AS (SELECT DISTINCT observed_on AS day FROM daily_market_metrics WHERE observed_on BETWEEN ? AND ?)
                SELECT day,risk_type,COUNT(*) AS value FROM dates d JOIN risk_events e
                 ON e.opened_on<=d.day AND (e.closed_on IS NULL OR e.closed_on>d.day)
                GROUP BY day,risk_type ORDER BY day,risk_type
                """,
                min,
                view.day);
    }

    public static <T> List<T> sample(List<T> items, int maximum) {
        if (items.size() <= maximum) return items;
        List<T> sampled = new ArrayList<>(maximum);
        for (int i = 0; i < maximum; i++) {
            sampled.add(items.get((int) ((long) i * (items.size() - 1) / (maximum - 1))));
        }
        return sampled;
    }
}
