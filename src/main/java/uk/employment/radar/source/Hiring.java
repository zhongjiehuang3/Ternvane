package uk.employment.radar.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jsoup.Jsoup;
import uk.employment.radar.model.*;
import uk.employment.radar.service.SyncService;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.regex.*;

import static uk.employment.radar.model.Db.*;

/** Only directory links are used for discovery. Listings come from the verified publisher. */
public final class Hiring {
    private final Db db;

    private record Batch(String digest, List<DemandFeeds.Entry> items) {}

    private final Map<String, Batch> initial = new HashMap<>();

    public Hiring(Db db) {
        this.db = db;
    }

    private static final String JOBS =
            "https://raw.githubusercontent.com/SimplifyJobs/New-Grad-Positions/dev/.github/scripts/listings.json";
    private static final String YC = "https://yc-oss.github.io/api/companies/all.json";
    private static final String GH = "https://boards-api.greenhouse.io/v1/boards/";
    private static final Pattern SLUG = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9_-]{1,88}");
    private static final Pattern LINK =
            Pattern.compile(
                    "https://(job-boards[.]greenhouse[.]io|boards[.]greenhouse[.]io|jobs[.]lever[.]co|jobs[.]ashbyhq[.]com)/([a-zA-Z0-9_-]+)(?:[/?#].*)?");

    public record Board(
            String id, long org, String number, String name, String provider, String slug) {
        public Board {
            if (!SLUG.matcher(slug).matches()
                    || !Set.of("greenhouse", "lever", "ashby").contains(provider)) {
                throw new IllegalArgumentException("Invalid board");
            }
        }

        public String url() {
            return switch (provider) {
                        case "greenhouse" -> "https://job-boards.greenhouse.io/";
                        case "lever" -> "https://jobs.lever.co/";
                        default -> "https://jobs.ashbyhq.com/";
                    }
                    + slug;
        }

        public String jobUrl(String job) {
            return url() + (provider.equals("greenhouse") ? "/jobs/" : "/") + job;
        }
    }

    record Employer(long id, String number, String name) {}

    static String key(String raw) {
        return Text.legal(raw)
                .core()
                .replaceFirst(" (UK|UNITED KINGDOM|GB)$", "")
                .replace(" ", "")
                .toLowerCase(Locale.ROOT);
    }

    static String[] target(String url) {
        var m = LINK.matcher(url);
        if (!m.matches() || !SLUG.matcher(m.group(2)).matches()) return null;
        String provider =
                switch (m.group(1)) {
                    case "jobs.lever.co" -> "lever";
                    case "jobs.ashbyhq.com" -> "ashby";
                    case "boards.greenhouse.io", "job-boards.greenhouse.io" -> "greenhouse";
                    default -> null;
                };
        return provider == null ? null : new String[] {provider, m.group(2)};
    }

    public List<Board> active() throws SQLException {
        return db.read(
                c -> {
                    List<Board> out = new ArrayList<>();
                    for (var r :
                            rows(
                                    c,
                                    "SELECT b.* FROM hiring_boards b JOIN market_index m ON"
                                            + " b.org_id=m.id AND b.company_number=m.company_number"
                                            + " ORDER BY b.source_id")) {
                        out.add(
                                new Board(
                                        str(r, "source_id"),
                                        id(r, "org_id"),
                                        str(r, "company_number"),
                                        str(r, "employer"),
                                        str(r, "provider"),
                                        str(r, "slug")));
                    }
                    return out;
                });
    }

    private void save(Board b, String via) throws SQLException {
        db.transaction(
                c -> {
                    update(
                            c,
                            db.ignore() + " INTO hiring_boards VALUES(?,?,?,?,?,?,?,?)",
                            b.id,
                            b.org,
                            b.number,
                            b.name,
                            b.provider,
                            b.slug,
                            via,
                            db.config.today().toString());
                    update(
                            c,
                            db.ignore() + " INTO data_sources VALUES (?,?,?,?,?,?)",
                            b.id,
                            b.name + " · UK vacancies",
                            b.url(),
                            "Employer content · check the original posting",
                            b.url(),
                            "UK hiring via " + b.provider + " · " + via);
                    return null;
                });
    }

    // Upgrade in place from earlier editions. Preserve source keys and revision references.
    public void migrate() throws SQLException {
        var old =
                db.read(
                        c ->
                                rows(
                                        c,
                                        "SELECT DISTINCT"
                                            + " d.source_id,d.org_id,d.organisation,m.company_number,s.url"
                                            + " FROM employer_demands d JOIN data_sources s ON"
                                            + " s.id=d.source_id JOIN market_index m ON"
                                            + " d.org_id=m.id WHERE d.kind='HIRING' AND"
                                            + " m.company_number IS NOT NULL AND d.source_id NOT IN"
                                            + " (SELECT source_id FROM hiring_boards)"));
        for (var r : old) {
            String[] parts = target(str(r, "url"));
            if (parts != null) {
                save(
                        new Board(
                                str(r, "source_id"),
                                id(r, "org_id"),
                                str(r, "company_number"),
                                str(r, "organisation"),
                                parts[0],
                                parts[1]),
                        "prior publication");
            }
        }
    }

    private static byte[] fetch(String url, int max) throws IOException {
        var res =
                Jsoup.connect(url)
                        .userAgent("Ternvane (+https://ternvane.zhongjiehuang.com/)")
                        .followRedirects(false)
                        .timeout(12000)
                        .ignoreContentType(true)
                        .maxBodySize(max)
                        .execute();
        if (res.statusCode() != 200 || res.bodyAsBytes().length >= max) {
            throw new IOException("Incomplete publisher response");
        }
        return res.bodyAsBytes();
    }

    private static String publisher(Board b) throws IOException {
        if (b.provider.equals("greenhouse")) {
            return JSON.readTree(fetch(GH + b.slug, 1_000_000)).path("name").asText("");
        }
        var page = Jsoup.parse(new String(fetch(b.url(), 4_000_000), StandardCharsets.UTF_8));
        return page.title().replaceFirst("(?i) (?:jobs|careers)$", "").strip();
    }

    private static void offer(Map<String, Board> out, Employer e, String link) {
        var t = target(link);
        if (t == null || e == null) return;
        String id = "job-" + hash(t[0] + "/" + t[1]).substring(0, 20);
        out.putIfAbsent(id, new Board(id, e.id, e.number, e.name, t[0], t[1]));
    }

    static Map<String, Employer> registry(Db db) throws SQLException {
        return db.read(
                c -> {
                    Map<String, Employer> index = new TreeMap<>();
                    try (var q =
                            c.prepareStatement(
                                    "SELECT id,company_number,name,company_name FROM market_index"
                                        + " WHERE company_number IS NOT NULL AND company_name IS"
                                        + " NOT NULL")) {
                        if (db.config.mysql) q.setFetchSize(Integer.MIN_VALUE);
                        try (var rs = q.executeQuery()) {
                            while (rs.next()) {
                                var e =
                                        new Employer(
                                                rs.getLong(1), rs.getString(2), rs.getString(3));
                                String k = key(e.name);
                                if (!SLUG.matcher(k).matches()
                                        || k.length() < 5
                                        || k.length() > 60
                                        || !k.equals(key(rs.getString(4)))) {
                                    continue;
                                }
                                index.merge(k, e, (a, b) -> new Employer(0, "", ""));
                            }
                        }
                    }
                    index.values().removeIf(e -> e.id == 0);
                    return index;
                });
    }

    // Reconcile the complete eligible register once per daily demand run.
    // Each row is a checkpoint, so changes to alphabetical order never skip companies.
    private record Hints(String website, List<String> links) {}

    static final String READY = "1970-01-01T00:00:00Z";
    private static final String LINKED = "9999-12-31T00:00:00Z";

    public SyncService.Result discover(Official.Progress progress) throws Exception {
        migrate();
        var index = registry(db);
        if (index.isEmpty()) {
            throw new IOException("No eligible companies. Previous queue retained.");
        }
        var choices = new TreeMap<String, Board>();
        var sites = new TreeMap<String, String>();
        int directories = 0;
        for (var dir : List.of(JOBS, YC)) {
            try (var parser = JSON.getFactory().createParser(fetch(dir, 30_000_000))) {
                if (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.START_ARRAY) {
                    throw new IOException("Invalid directory");
                }
                while (parser.nextToken() == com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
                    JsonNode row = JSON.readTree(parser);
                    String k = key(row.path(dir.equals(YC) ? "name" : "company_name").asText(""));
                    var e = index.get(k);
                    if (e == null) continue;
                    if (dir.equals(YC)) {
                        if (row.path("status").asText().equals("Active")) {
                            try {
                                String host = URI.create(row.path("website").asText("")).getHost();
                                if (host != null && host.length() <= 253) {
                                    sites.put(k, "https://" + host);
                                }
                            } catch (IllegalArgumentException ignored) {
                            }
                        }
                    } else {
                        offer(choices, e, row.path("url").asText(""));
                    }
                }
                if (parser.currentToken() != com.fasterxml.jackson.core.JsonToken.END_ARRAY) {
                    throw new IOException("Incomplete directory");
                }
                directories++;
            } catch (IOException ex) {
                System.err.println(
                        "Hiring directory unavailable: "
                                + (dir.equals(YC) ? "YC OSS" : "SimplifyJobs"));
            }
        }
        var linked = new HashSet<Long>();
        for (Board b : active()) linked.add(b.org);
        var links = new HashMap<Long, List<String>>();
        for (Board b : choices.values()) {
            links.computeIfAbsent(b.org, x -> new ArrayList<>()).add(b.url());
        }
        int total = index.size();
        reconcile(index, linked, sites, links, directories == 2);
        var result = scan(progress);
        return new SyncService.Result(
                directories == 0 ? "FAILED" : result.status(),
                total
                        + " unique companies, "
                        + directories
                        + "/2 link directories, "
                        + sites.size()
                        + " matched websites, "
                        + choices.size()
                        + " candidate boards, "
                        + result.note(),
                null,
                result.records());
    }

    void reconcile(
            Map<String, Employer> index,
            Set<Long> linked,
            Map<String, String> sites,
            Map<Long, List<String>> links,
            boolean complete)
            throws SQLException {
        db.transaction(
                c -> {
                    // Only write new, invalidated or changed rows. Keep previous hints during
                    // directory outages.
                    try (var del = c.prepareStatement("DELETE FROM hiring_scan WHERE org_id=?");
                            var ins =
                                    c.prepareStatement(
                                            "INSERT INTO"
                                                + " hiring_scan(org_id,company_number,name_key,hints,priority,due_at,checked_on,scan_state)"
                                                + " VALUES(?,?,?,?,?,?,?,?)")) {
                        var stale = new ArrayList<Long>();
                        var today = db.config.today().toString();
                        try (var q =
                                c.prepareStatement(
                                        "SELECT org_id,name_key,company_number,scan_state,hints"
                                            + " FROM hiring_scan")) {
                            if (db.config.mysql) q.setFetchSize(Integer.MIN_VALUE);
                            try (var rs = q.executeQuery()) {
                                while (rs.next()) {
                                    long org = rs.getLong(1);
                                    String k = rs.getString(2);
                                    var e = index.get(k);
                                    if (e != null
                                            && e.id == org
                                            && e.number.equals(rs.getString(3))
                                            && linked.contains(org)
                                                    == "LINKED".equals(rs.getString(4))
                                            && ((!complete
                                                            && !sites.containsKey(k)
                                                            && !links.containsKey(org))
                                                    || rs.getString(5)
                                                            .equals(hints(k, org, sites, links)))) {
                                        index.remove(k);
                                    } else {
                                        stale.add(org);
                                    }
                                }
                            }
                        }
                        int n = 0;
                        for (long id : stale) {
                            del.setLong(1, id);
                            del.addBatch();
                            if (++n % 500 == 0) del.executeBatch();
                        }
                        del.executeBatch();
                        n = 0;
                        for (var item : index.entrySet()) {
                            String k = item.getKey();
                            var e = item.getValue();
                            boolean known = linked.contains(e.id);
                            int priority =
                                    links.containsKey(e.id) ? 0 : sites.containsKey(k) ? 1 : 2;
                            bind(
                                    ins,
                                    e.id,
                                    e.number,
                                    k,
                                    hints(k, e.id, sites, links),
                                    priority,
                                    known ? LINKED : READY,
                                    known ? today : null,
                                    known ? "LINKED" : "PENDING");
                            ins.addBatch();
                            if (++n % 500 == 0) ins.executeBatch();
                        }
                        ins.executeBatch();
                    }
                    return null;
                });
    }

    private static String hints(
            String key, long id, Map<String, String> sites, Map<Long, List<String>> links) {
        if (!sites.containsKey(key) && !links.containsKey(id)) return "";
        return encode(new Hints(sites.get(key), links.getOrDefault(id, List.of())));
    }

    public boolean due() throws SQLException {
        return db.read(
                c ->
                        one(c, "SELECT org_id FROM hiring_scan WHERE due_at<=? LIMIT 1", now())
                                != null);
    }

    public Set<String> newBoards() {
        return Set.copyOf(initial.keySet());
    }

    public SyncService.Result scan(Official.Progress progress) throws Exception {
        long until =
                System.nanoTime()
                        + Duration.ofSeconds(
                                        Math.clamp(
                                                db.config.integer("hiring.batch.seconds", 150),
                                                10,
                                                210))
                                .toNanos();
        var now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var pending =
                db.read(
                        c ->
                                rows(
                                        c,
                                        """
                        SELECT q.org_id,q.name_key,q.company_number,q.hints,m.name,m.company_name
                        FROM hiring_scan q JOIN market_index m ON m.id=q.org_id AND m.company_number=q.company_number
                        WHERE q.due_at<=? ORDER BY q.priority,q.due_at,q.org_id LIMIT 256
                        """,
                                        now.toString()));
        int checked = 0, found = 0, retries = 0;
        var known = new HashSet<String>();
        var linked = new HashSet<Long>();
        for (Board b : active()) {
            known.add(b.url());
            linked.add(b.org);
        }
        for (var row : pending) {
            if (System.nanoTime() >= until) break;
            var e = new Employer(id(row, "org_id"), str(row, "company_number"), str(row, "name"));
            String k = str(row, "name_key");
            if (!k.equals(key(e.name))
                    || !k.equals(key(Objects.toString(row.get("company_name"), "")))) {
                continue;
            }
            String raw = str(row, "hints");
            var h = raw.isEmpty() ? new Hints(null, List.of()) : JSON.readValue(raw, Hints.class);
            var candidates = new LinkedHashMap<String, Board>();
            for (String url : h.links) offer(candidates, e, url);
            if (h.website != null) {
                for (var url : Careers.links(h.website, k)) offer(candidates, e, url);
            }
            var direct = Set.copyOf(candidates.keySet());
            for (String host :
                    List.of("job-boards.greenhouse.io", "jobs.lever.co", "jobs.ashbyhq.com")) {
                offer(candidates, e, "https://" + host + "/" + k);
            }
            boolean retry = false, limited = false;
            for (var b : candidates.values()) {
                if (linked.contains(e.id)) break;
                if (known.contains(b.url())) continue;
                Thread.sleep(250);
                try {
                    String name = publisher(b).strip();
                    if (name.isBlank() || name.length() > 140 || !key(name).equals(k)) continue;
                    Board verified = new Board(b.id, b.org, b.number, name, b.provider, b.slug);
                    var batch = download(verified, null);
                    save(
                            verified,
                            h.links.contains(b.url())
                                    ? "SimplifyJobs"
                                    : direct.contains(b.id) ? "careers page" : "register name");
                    initial.put(b.id, batch);
                    linked.add(e.id);
                    known.add(b.url());
                    found++;
                } catch (org.jsoup.HttpStatusException ex) {
                    int code = ex.getStatusCode();
                    if (code == 429) {
                        limited = true;
                        retry = true;
                        break;
                    }
                    if (code >= 500 || code == 408 || code == 403) retry = true;
                } catch (IOException ex) {
                    if (!(ex instanceof DemandFeeds.NoUKJobs)) retry = true;
                } catch (IllegalArgumentException | DateTimeException ex) {
                    retry = true;
                }
            }
            boolean matched = linked.contains(e.id);
            boolean failed = retry && !matched;
            String state = matched ? "LINKED" : failed ? "RETRY" : "NO_MATCH";
            String due =
                    matched
                            ? LINKED
                            : now.plus(failed ? Duration.ofHours(24) : Duration.ofDays(30))
                                    .toString();
            db.read(
                    c ->
                            update(
                                    c,
                                    "UPDATE hiring_scan SET"
                                        + " scan_state=?,due_at=?,checked_on=COALESCE(?,checked_on),priority=CASE"
                                        + " WHEN ?='RETRY' THEN 1 ELSE priority END WHERE org_id=?",
                                    state,
                                    due,
                                    failed ? null : db.config.today().toString(),
                                    state,
                                    e.id));
            checked++;
            if (failed) retries++;
            if (checked % 10 == 0) progress.report("verifying", null, null, (long) checked);
            if (limited) break;
        }
        return new SyncService.Result(
                found > 0 ? "UPDATED" : "NO_DATA_CHANGE",
                checked
                        + " companies attempted, "
                        + retries
                        + " deferred, "
                        + found
                        + " new UK boards",
                null,
                (long) found);
    }

    public SyncService.Result updateJobs(
            Board b, uk.employment.radar.service.DemandCollector collector) throws Exception {
        var batch = initial.remove(b.id);
        String marker = "jobs.digest." + b.id;
        if (batch == null) {
            String actual = publisher(b);
            if (!key(actual).equals(key(b.name))) {
                throw new IOException("Publisher name changed. Review required.");
            }
            var prev =
                    db.read(
                            c ->
                                    one(
                                            c,
                                            "SELECT setting_value FROM system_settings WHERE"
                                                    + " setting_key=?",
                                            marker));
            batch = download(b, prev == null ? null : str(prev, "setting_value"));
        }
        var at = Instant.now();
        if (batch.items == null) {
            int n =
                    db.read(
                            c ->
                                    update(
                                            c,
                                            "UPDATE employer_demands SET last_seen=? WHERE"
                                                    + " source_id=? AND closed_on IS NULL",
                                            db.config.today().toString(),
                                            b.id));
            return new SyncService.Result(
                    "NO_DATA_CHANGE", "Complete feed unchanged", null, (long) n);
        }
        return collector.apply(b.id, batch.items, at, at, batch.digest);
    }

    private Batch download(Board b, String prior) throws IOException {
        String base =
                switch (b.provider) {
                    case "greenhouse" -> GH + b.slug + "/jobs?content=true";
                    case "ashby" ->
                            "https://api.ashbyhq.com/posting-api/job-board/"
                                    + b.slug
                                    + "?includeCompensation=true";
                    default -> "https://api.lever.co/v0/postings/" + b.slug + "?mode=json";
                };
        byte[] bytes = fetch(base, 15_000_000);
        String sig = HexFormat.of().formatHex(sha256().digest(bytes));
        return new Batch(sig, sig.equals(prior) ? null : parse(b, JSON.readTree(bytes)));
    }

    public static List<DemandFeeds.Entry> parse(Board b, JsonNode response) throws IOException {
        if (response == null) throw new IOException("Missing jobs");
        if (b.provider.equals("greenhouse")) return DemandFeeds.vacancies(b, response);
        boolean lever = b.provider.equals("lever");
        JsonNode jobs = lever ? response : response.path("jobs");
        if (!jobs.isArray()) throw new IOException("Incomplete board");
        ObjectNode normalized = JSON.createObjectNode();
        var rows = normalized.putArray("jobs");
        for (var job : jobs) {
            if (!lever && !job.path("isListed").asBoolean(true)) continue;
            String id = job.path("id").asText("");
            if (!job.path(lever ? "hostedUrl" : "jobUrl").asText("").equals(b.jobUrl(id))) {
                throw new IOException("Publisher mismatch");
            }
            String body = job.path(lever ? "description" : "descriptionHtml").asText("");
            if (lever) {
                for (var block : job.path("lists")) {
                    body +=
                            "<h3>"
                                    + block.path("text").asText("")
                                    + "</h3>"
                                    + block.path("content").asText("");
                }
                body += job.path("additional").asText("");
            }
            String at =
                    lever
                            ? Instant.ofEpochMilli(job.path("createdAt").asLong()).toString()
                            : job.path("publishedAt").asText("");
            if (at.isBlank() || at.startsWith("1970-")) {
                throw new IOException("Missing publication time");
            }
            String location =
                    lever
                            ? job.path("categories").path("location").asText("")
                            : job.path("location").asText("");
            if (!lever) {
                String country =
                        job.path("address").path("postalAddress").path("addressCountry").asText("");
                if (!country.isEmpty()
                        && !Set.of("GB", "UK", "GBR", "United Kingdom").contains(country)) {
                    continue;
                }
                if ("GB".equals(country) && !location.contains("United Kingdom")) {
                    location += " · UK";
                }
            }
            var row =
                    rows.addObject()
                            .put("id", id)
                            .put("title", job.path(lever ? "text" : "title").asText(""))
                            .put("content", body)
                            .put("updated_at", at);
            row.putObject("location").put("name", location);
        }
        return DemandFeeds.vacancies(b, normalized);
    }
}
