package uk.employment.radar.web;

import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.*;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import uk.employment.radar.Config;
import uk.employment.radar.model.Db;
import uk.employment.radar.model.Text;
import uk.employment.radar.service.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.logging.Logger;

import static uk.employment.radar.model.Db.*;

public final class RadarController extends HttpServlet {
    private static final Logger LOG = Logger.getLogger(RadarController.class.getName());
    private static final TypeReference<Map<String, Object>> MAPPED = new TypeReference<>() {};
    private static final Set<String> TASKS =
            Set.of(
                    "all",
                    "accounts",
                    "basic",
                    "sponsor",
                    "match",
                    "charts",
                    "demand",
                    "maintenance",
                    "report",
                    "retry");
    private static final Set<String> EXPENSIVE =
            Set.of(
                    "locations",
                    "overview",
                    "geography",
                    "industry",
                    "salary",
                    "financial",
                    "growth",
                    "ranking",
                    "quality",
                    "options",
                    "replay",
                    "risks");
    private Db db;
    private Market market;
    private EmployerAnalysis employers;
    private Semaphore queries;
    private final Map<String, Cached> cache = new LinkedHashMap<>(48, .75f, true);

    private record Cached(byte[] body, long expires) {}

    @Override
    public void init() throws ServletException {
        try {
            Config config = new Config();
            db = new Db(config);
            queries = new Semaphore(config.integer("web.parallel.queries", 3));
            market = new Market(db);
            employers = new EmployerAnalysis(db);
        } catch (Exception e) {
            throw new ServletException("Could not open the Employment Radar database", e);
        }
    }

    @Override
    public void destroy() {
        if (db != null) db.close();
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String route = route(req);
        if (route.equals("highlights")) {
            resp.setHeader("Access-Control-Allow-Origin", "https://www.zhongjiehuang.com");
        }
        String cacheKey = route + "?" + req.getQueryString();
        if (EXPENSIVE.contains(route)) {
            byte[] hot = getCache(cacheKey);
            if (hot != null) {
                json(resp, 200, hot);
                return;
            }
        }
        if (!queries.tryAcquire()) {
            json(resp, 503, object("error", "Queries are busy. Try again shortly."));
            return;
        }
        try {
            if (route.equals("export")) {
                export(req, resp);
                return;
            }
            Market.Filter filter = filter(req);
            var result = db.read(c -> get(c, route, req, filter));
            if (result == null) {
                json(resp, 404, object("error", "Record or endpoint not found"));
                return;
            }
            byte[] payload = JSON.writeValueAsBytes(result);
            if (EXPENSIVE.contains(route) && payload.length < 1_250_000) {
                synchronized (cache) {
                    cache.put(cacheKey, new Cached(payload, System.currentTimeMillis() + 35_000));
                    if (cache.size() > 24) cache.remove(cache.keySet().iterator().next());
                }
            }
            json(resp, 200, payload);
        } catch (IllegalArgumentException e) {
            json(resp, 400, object("error", e.getMessage()));
        } catch (SQLException e) {
            LOG.warning(
                    "Read failed for " + route + " (" + e.getSQLState() + "): " + e.getMessage());
            json(
                    resp,
                    503,
                    object("error", "A database query failed. See Data Quality and server logs."));
        } finally {
            queries.release();
        }
    }

    private byte[] getCache(String key) {
        synchronized (cache) {
            var row = cache.get(key);
            if (row == null) return null;
            if (row.expires < System.currentTimeMillis()) {
                cache.remove(key);
                return null;
            }
            return row.body;
        }
    }

    private Object get(Connection c, String route, HttpServletRequest req, Market.Filter filter)
            throws SQLException {
        switch (route) {
            case "highlights" -> {
                return DemandCollector.highlights(c, db.config.today());
            }
            case "health" -> {
                return object(
                        "status",
                        "ok",
                        "node",
                        db.config.get("node.name", "local"),
                        "database",
                        db.config.mysql ? "MySQL" : "SQLite",
                        "validSnapshots",
                        number(c, "SELECT COUNT(*) FROM sponsor_snapshots WHERE valid=1"));
            }
            case "meta" -> {
                return object(
                        "today",
                        db.config.today().toString(),
                        "zone",
                        db.config.zone.toString(),
                        "node",
                        db.config.get("node.name", "local"),
                        "database",
                        db.config.mysql ? "MySQL" : "SQLite",
                        "threshold",
                        Market.DEFAULT_THRESHOLD,
                        "weights",
                        EmployerAnalysis.DEFAULT_WEIGHTS,
                        "currencies",
                        rows(c, "SELECT DISTINCT currency FROM financial_reports ORDER BY currency")
                                .stream()
                                .map(row -> str(row, "currency"))
                                .toList(),
                        "updated",
                        number(
                                c,
                                "SELECT COALESCE(MAX(id),0) FROM data_sync_runs WHERE status='UPDATED'"),
                        "schedule",
                        Scheduler.schedule(db.config),
                        "chartVersion",
                        DailyJobs.VERSION,
                        "model",
                        EmployerAnalysis.VERSION,
                        "adminConfigured",
                        !db.config.get("admin.token", "").isBlank(),
                        "latest",
                        one(
                                c,
                                """
                         SELECT published_on,fetched_at FROM source_files WHERE source_id='sponsor' AND status='PROCESSED'
                         ORDER BY published_on DESC,id DESC LIMIT 1
                         """));
            }
            case "timeline" -> {
                return market.timeline(c, filter);
            }
            case "dates" -> {
                return market.dates(c);
            }
            case "reports" -> {
                return report(c, filter.date());
            }
            default -> {}
        }
        var view = market.view(c, filter);
        if (route.startsWith("company/")) {
            long id = safeId(route.substring("company/".length()));
            var item = market.company(c, view, id);
            if (item != null && item.get("profile") != null) {
                @SuppressWarnings("unchecked")
                var profile = (Map<String, Object>) item.get("profile");
                String number = str(profile, "company_number");
                var supplements =
                        rows(
                                c,
                                """
                        SELECT * FROM api_cache WHERE resource_key IN (?,?) AND SUBSTRING(stored_at,1,10)<=? ORDER BY resource_key
                        """,
                                "/company/" + number,
                                "/company/"
                                        + number
                                        + "/filing-history?category=accounts&items_per_page=25",
                                view.day());
                item.put("apiVerification", supplements);
            }
            return item;
        }
        if (route.equals("quality")) return market.quality(c, view);
        if (route.equals("options")) return market.options(c, view);
        if (!view.available()) return Market.empty(view);
        String dimension = "town".equals(req.getParameter("dimension")) ? "town" : "county";
        String first =
                filter.start() == null
                        ? LocalDate.parse(view.day()).minusDays(365).toString()
                        : filter.start();
        return switch (route) {
            case "overview" -> market.summary(c, view, filter);
            case "companies" ->
                    market.companies(
                            c, view, filter, viewer(req), bool(req, "watch"), bool(req, "review"));
            case "sponsorship" -> market.changes(c, view, filter);
            case "locations" ->
                    object(
                            "available",
                            true,
                            "rows",
                            market.places(c, view, filter, dimension, 12));
            case "geography" ->
                    new Segments(db).breakdown(c, view, filter, dimension, threshold(req), first);
            case "industry" ->
                    new Segments(db).breakdown(c, view, filter, "sic", threshold(req), first);
            case "financial", "growth" ->
                    employers.financial(
                            c,
                            view,
                            filter,
                            enumerate(req, "currency", "GBP", "[A-Z]{3}"),
                            enumerate(req, "statement", "ANY", "ANY|ENTITY|GROUP|UNCLASSIFIED"));
            case "salary" -> employers.salary(c, view, filter, threshold(req));
            case "ranking" ->
                    employers.ranking(
                            c,
                            view,
                            filter,
                            threshold(req),
                            weights(req),
                            "limited".equals(req.getParameter("tier"))
                                    ? "Limited coverage"
                                    : "High coverage");
            case "risks" -> new Segments(db).risks(c, view, filter, req.getParameter("type"));
            case "replay" ->
                    object(
                            "available",
                            true,
                            "overview",
                            market.summary(c, view, filter),
                            "industries",
                            market.sectors(c, view, filter, 18),
                            "places",
                            market.places(c, view, filter, dimension, 18),
                            "leaders",
                            employers
                                    .ranking(
                                            c,
                                            view,
                                            filter,
                                            threshold(req),
                                            weights(req),
                                            "High coverage")
                                    .get("rows"));
            default -> null;
        };
    }

    private Map<String, Object> report(Connection c, String date) throws SQLException {
        var history =
                rows(
                        c,
                        """
                SELECT observed_on AS day,MAX(revision) AS revision,MAX(generated_at) AS generated_at
                FROM daily_intelligence_reports WHERE snapshot_file_id IS NULL OR snapshot_file_id IN
                   (SELECT file_id FROM sponsor_snapshots WHERE valid=1) GROUP BY observed_on ORDER BY day DESC LIMIT 800
                """);
        if (date == null && !history.isEmpty()) date = str(history.getFirst(), "day");
        var report =
                date == null
                        ? null
                        : one(
                                c,
                                "SELECT * FROM daily_intelligence_reports WHERE observed_on=?"
                                        + " AND (snapshot_file_id IS NULL OR snapshot_file_id IN"
                                        + " (SELECT file_id FROM sponsor_snapshots WHERE valid=1))"
                                        + " ORDER BY revision DESC LIMIT 1",
                                date);
        Map<String, Object> body =
                report == null ? null : decode(str(report, "report_json"), MAPPED);
        if (body != null) DemandCollector.expand(c, body);
        return object(
                "available",
                report != null,
                "history",
                history,
                "report",
                body,
                "revision",
                report == null ? null : report.get("revision"),
                "generatedAt",
                report == null ? null : report.get("generated_at"));
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String route = route(req);
        try {
            var data = req.getInputStream().readNBytes(4097);
            if (data.length > 4096) {
                json(resp, 413, object("error", "Request too large"));
                return;
            }
            var body = JSON.readTree(data);
            if (body == null || !body.isObject()) {
                throw new IllegalArgumentException("A JSON object is required");
            }
            if (route.equals("watchlist")) {
                String viewer = viewer(req);
                if (viewer == null) throw new IllegalArgumentException("Missing watchlist key");
                long id = body.path("id").asLong();
                boolean add = body.path("watch").asBoolean();
                db.transaction(
                        c -> {
                            if (number(c, "SELECT COUNT(*) FROM organisations WHERE id=?", id) != 1) {
                                throw new IllegalArgumentException("Unknown organisation");
                            }
                            if (add) {
                                if (number(
                                                c,
                                                "SELECT COUNT(*) FROM watchlists WHERE viewer_hash=?",
                                                viewer)
                                        >= 80) {
                                    throw new IllegalArgumentException(
                                            "Watchlist is limited to 80 organisations");
                                }
                                update(
                                        c,
                                        db.ignore() + " INTO watchlists VALUES (?,?,?)",
                                        viewer,
                                        id,
                                        now());
                            } else {
                                update(
                                        c,
                                        "DELETE FROM watchlists WHERE viewer_hash=? AND org_id=?",
                                        viewer,
                                        id);
                            }
                            return null;
                        });
                json(resp, 200, object("watch", add));
                return;
            }
            if (!route.equals("admin")) {
                json(resp, 404, object("error", "Endpoint not found"));
                return;
            }
            String token = db.config.get("admin.token", "");
            String sent = req.getHeader("X-Radar-Admin");
            if (token.isBlank()
                    || sent == null
                    || !MessageDigest.isEqual(
                            sent.getBytes(StandardCharsets.UTF_8),
                            token.getBytes(StandardCharsets.UTF_8))) {
                json(resp, 403, object("error", "Valid administrative key required"));
                return;
            }
            String command = body.path("command").asText();
            if (!Set.of("sync", "review", "verify", "rollback", "status").contains(command)) {
                throw new IllegalArgumentException("Unknown command");
            }
            if (command.equals("status")) {
                json(
                        resp,
                        200,
                        (Object)
                                db.read(
                                        c ->
                                                rows(
                                                        c,
                                                        "SELECT id,command_type,queued_at,finished_at,command_status,outcome"
                                                                + " FROM admin_commands ORDER BY id DESC"
                                                                + " LIMIT 30")));
                return;
            }
            if (command.equals("sync") && !TASKS.contains(body.path("task").asText())) {
                throw new IllegalArgumentException("Unknown sync task");
            }
            if (command.equals("rollback") && !body.path("confirm").asBoolean()) {
                throw new IllegalArgumentException(
                        "Confirm rollback of the latest sponsor release");
            }
            long id =
                    db.transaction(
                            c -> {
                                if (number(
                                                c,
                                                "SELECT COUNT(*) FROM admin_commands WHERE command_status IN ('QUEUED','RUNNING')")
                                        >= 5) {
                                    throw new IllegalArgumentException(
                                            "Administrative queue is full");
                                }
                                return insert(
                                        c,
                                        "INSERT INTO admin_commands(command_type,arguments,queued_at,command_status)"
                                                + " VALUES (?,?,?,'QUEUED')",
                                        command,
                                        body.toString(),
                                        now());
                            });
            json(resp, 202, object("id", id, "status", "QUEUED"));
        } catch (IllegalArgumentException | com.fasterxml.jackson.core.JsonProcessingException e) {
            json(
                    resp,
                    400,
                    object(
                            "error",
                            "Invalid request"
                                    + (e instanceof IllegalArgumentException
                                            ? " · " + e.getMessage()
                                            : "")));
        } catch (SQLException e) {
            json(resp, 503, object("error", "Database write failed"));
        }
    }

    private void export(HttpServletRequest req, HttpServletResponse resp)
            throws SQLException, IOException {
        var p = filter(req);
        var limited =
                new Market.Filter(
                        p.date(),
                        p.start(),
                        p.exact(),
                        p.scope(),
                        p.query(),
                        p.towns(),
                        p.counties(),
                        p.sics(),
                        p.multi(),
                        1000,
                        p.page());
        List<Map<String, Object>> results =
                db.read(
                        c -> {
                            var view = market.view(c, limited);
                            if (!view.available()) return List.of();
                            return switch (enumerate(
                                    req,
                                    "dataset",
                                    "companies",
                                    "companies|geography|industry|salary|ranking|changes")) {
                                case "geography" ->
                                        market.geo(
                                                c,
                                                view,
                                                limited,
                                                req.getParameter("dimension"),
                                                1000);
                                case "industry" -> market.industry(c, view, limited, 1500);
                                case "changes" -> list(market.changes(c, view, limited), "events");
                                case "salary" ->
                                        list(
                                                employers.salary(c, view, limited, threshold(req)),
                                                "rows");
                                case "ranking" ->
                                        list(
                                                employers.ranking(
                                                        c,
                                                        view,
                                                        limited,
                                                        threshold(req),
                                                        weights(req),
                                                        "limited".equals(req.getParameter("tier"))
                                                                ? "Limited coverage"
                                                                : "High coverage"),
                                                "rows");
                                default ->
                                        list(
                                                market.companies(
                                                        c,
                                                        view,
                                                        limited,
                                                        viewer(req),
                                                        bool(req, "watch"),
                                                        bool(req, "review")),
                                                "rows");
                            };
                        });
        resp.setContentType("text/csv; charset=UTF-8");
        resp.setHeader("Content-Disposition", "attachment; filename=employment-radar.csv");
        Set<String> fields = new LinkedHashSet<>();
        results.forEach(row -> fields.addAll(row.keySet()));
        try (var csv = new CSVPrinter(resp.getWriter(), CSVFormat.RFC4180)) {
            csv.printRecord(fields);
            for (var row : results) {
                var line = new ArrayList<Object>();
                for (String column : fields) line.add(safeCell(row.get(column)));
                csv.printRecord(line);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> map, String key) {
        return (List<Map<String, Object>>) map.getOrDefault(key, List.of());
    }

    private static Object safeCell(Object value) {
        if (value == null) return "";
        var text = value instanceof String s ? s : value instanceof Number ? null : encode(value);
        if (text == null) return value;
        if (!text.isEmpty() && "=+-@\t\r\n".indexOf(text.charAt(0)) >= 0) {
            return "'" + text;
        }
        return text;
    }

    private Market.Filter filter(HttpServletRequest req) {
        String date = day(req.getParameter("date"));
        String from = day(req.getParameter("from"));
        String term = Optional.ofNullable(req.getParameter("q")).orElse("").strip();
        if (term.length() > 160) throw new IllegalArgumentException("Search term is too long");
        return new Market.Filter(
                date,
                from,
                bool(req, "exact"),
                enumerate(req, "scope", "a", "a|skilled|all"),
                term,
                options(req, "town", Text::key),
                options(req, "county", Text::key),
                options(req, "sic", value -> value.matches("\\d{5}") ? value : "Unknown"),
                bool(req, "multi"),
                integer(req, "limit", 25, 1, 100),
                integer(req, "page", 1, 1, 20_000));
    }

    private static List<String> options(
            HttpServletRequest req,
            String key,
            java.util.function.Function<String, String> mapper) {
        String[] values = req.getParameterValues(key);
        if (values == null) return List.of();
        if (values.length > 30) {
            throw new IllegalArgumentException("Select at most 30 " + key + " filters");
        }
        return Arrays.stream(values)
                .filter(s -> !s.isBlank() && s.length() <= 250)
                .map(mapper)
                .distinct()
                .toList();
    }

    private static boolean bool(HttpServletRequest req, String name) {
        return "1".equals(req.getParameter(name));
    }

    private static String day(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return LocalDate.parse(raw).toString();
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("Use an ISO date");
        }
    }

    private static int integer(HttpServletRequest req, String key, int fallback, int min, int max) {
        String v = req.getParameter(key);
        if (v == null) return fallback;
        try {
            int number = Integer.parseInt(v);
            if (number >= min && number <= max) return number;
        } catch (NumberFormatException ignored) {
        }
        throw new IllegalArgumentException("Invalid " + key);
    }

    private static String enumerate(
            HttpServletRequest req, String key, String fallback, String regex) {
        String value = req.getParameter(key);
        if (value == null) return fallback;
        if (!value.matches(regex)) throw new IllegalArgumentException("Invalid " + key);
        return value;
    }

    private static int threshold(HttpServletRequest req) {
        return integer(req, "threshold", Market.DEFAULT_THRESHOLD, 5000, 500000);
    }

    private static List<Double> weights(HttpServletRequest req) {
        String raw = req.getParameter("weights");
        if (raw == null) return EmployerAnalysis.DEFAULT_WEIGHTS;
        if (!raw.matches("\\d{1,3}(,\\d{1,3}){4}")) {
            throw new IllegalArgumentException("Enter five integer weights");
        }
        var values = Arrays.stream(raw.split(",")).map(Double::valueOf).toList();
        if (values.stream().anyMatch(v -> v > 100)) {
            throw new IllegalArgumentException("Weight outside 0 to 100");
        }
        return values;
    }

    private static String viewer(HttpServletRequest req) {
        String key = req.getHeader("X-Radar-Viewer");
        if (key != null && key.matches("[a-f0-9]{48}")) {
            return hash(key);
        }
        return null;
    }

    private static long safeId(String value) {
        if (!value.matches("[1-9][0-9]{0,14}")) {
            throw new IllegalArgumentException("Invalid organisation ID");
        }
        return Long.parseLong(value);
    }

    private static String route(HttpServletRequest req) {
        return Optional.ofNullable(req.getPathInfo()).orElse("").replaceFirst("^/", "");
    }

    private static void json(HttpServletResponse resp, int status, Object body) throws IOException {
        json(resp, status, JSON.writeValueAsBytes(body));
    }

    private static void json(HttpServletResponse resp, int status, byte[] body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=UTF-8");
        resp.getOutputStream().write(body);
    }
}
