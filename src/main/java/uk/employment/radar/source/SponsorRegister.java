package uk.employment.radar.source;

import org.apache.commons.csv.CSVFormat;
import uk.employment.radar.model.Db;
import uk.employment.radar.model.Text;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;

import static uk.employment.radar.model.Db.*;

public final class SponsorRegister {
    public static final String SKILLED = "Skilled Worker";
    public static final String A = "Worker (A rating)";
    public static final String B = "Worker (B rating)";
    private static final String SEPARATOR = "\u001f";
    private static final Pattern RATING = Pattern.compile("(?i).+\\((?:[A-Za-z -]+) rating\\)");
    private static final CSVFormat CSV =
            CSVFormat.DEFAULT.builder().setIgnoreEmptyLines(false).get();
    private final Db db;
    private final Official official;

    public SponsorRegister(Db db, Official official) {
        this.db = db;
        this.official = official;
    }

    public record Pair(String rating, String route) implements Comparable<Pair> {
        public String key() {
            return rating + SEPARATOR + route;
        }

        @Override
        public int compareTo(Pair other) {
            return key().compareTo(other.key());
        }
    }

    public record Organisation(String name, String town, String county, Set<Pair> pairs) {
        String identity() {
            return key(name, town, county);
        }

        boolean skilled() {
            return pairs.stream().anyMatch(pair -> SKILLED.equals(pair.route));
        }

        boolean aSkilled() {
            return pairs.contains(new Pair(A, SKILLED));
        }

        Set<String> ratings() {
            return labels(pairs, true);
        }

        Set<String> routes() {
            return labels(pairs, false);
        }
    }

    public record Readout(
            SortedMap<String, Organisation> organisations,
            long rows,
            long duplicates,
            long missingTown,
            long missingCounty,
            long nonstandardRatings,
            String fingerprint) {}

    public record Outcome(boolean changed, long rows, String detail) {}

    public static String key(String name, String town, String county) {
        return hash(Text.key(name) + SEPARATOR + Text.key(town) + SEPARATOR + Text.key(county));
    }

    private static Set<String> labels(Collection<Pair> pairs, boolean rating) {
        Set<String> values = new TreeSet<>();
        for (Pair pair : pairs) values.add(rating ? pair.rating : pair.route);
        return values;
    }

    public static Readout parse(Path path, Official.Progress progress)
            throws IOException, SQLException {
        long size = Files.size(path);
        if (size == 0) throw new IOException("Sponsor CSV is empty");
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
            file.seek(size - 1);
            int last = file.read();
            if (last != '\n' && last != '\r') {
                throw new IOException("Sponsor CSV has an incomplete final line");
            }
        }
        SortedMap<String, Organisation> organisations = new TreeMap<>();
        long count = 0, duplicates = 0, missingTown = 0, missingCounty = 0, nonstandard = 0;
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8);
                var csv = CSV.parse(reader)) {
            var iterator = csv.iterator();
            if (!iterator.hasNext()) throw new IOException("Missing CSV header");
            var header = iterator.next().stream().map(Text::norm).toList();
            if (!header.equals(
                    List.of("ORGANISATION NAME", "TOWN CITY", "COUNTY", "TYPE RATING", "ROUTE"))) {
                throw new IOException("Unexpected Sponsor Register CSV columns");
            }
            while (iterator.hasNext()) {
                var row = iterator.next();
                if (row.size() != 5) {
                    throw new IOException(
                            "Unexpected Sponsor Register CSV row width at "
                                    + row.getRecordNumber());
                }
                String name = Text.tidy(row.get(0)),
                        town = Text.tidy(row.get(1)),
                        county = Text.tidy(row.get(2));
                String rating = Text.tidy(row.get(3)), route = Text.tidy(row.get(4));
                if (name.isEmpty()
                        || rating.isEmpty()
                        || route.isEmpty()
                        || name.length() > 400
                        || town.length() > 250
                        || county.length() > 250
                        || rating.length() > 150
                        || route.length() > 200) {
                    throw new IOException(
                            "Invalid required field in Sponsor Register row "
                                    + row.getRecordNumber());
                }
                var org = new Organisation(name, town, county, new TreeSet<>());
                var record = organisations.computeIfAbsent(org.identity(), ignored -> org);
                if (!record.pairs.add(new Pair(rating, route))) duplicates++;
                if (town.isEmpty()) missingTown++;
                if (county.isEmpty()) missingCounty++;
                if (!RATING.matcher(rating).matches()) nonstandard++;
                if (++count % 25000 == 0) progress.report("parsing register", size, size, count);
            }
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        var sha = sha256();
        organisations.forEach(
                (key, org) -> {
                    sha.update((key + "\n").getBytes(StandardCharsets.UTF_8));
                    for (var pair : org.pairs) {
                        sha.update((pair.key() + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                });
        return new Readout(
                organisations,
                count,
                duplicates,
                missingTown,
                missingCounty,
                nonstandard,
                HexFormat.of().formatHex(sha.digest()));
    }

    public Outcome importFile(Official.FileRef file, Official.Progress progress)
            throws IOException, SQLException {
        Readout data = parse(official.verified(file), progress);
        int minimum = db.config.integer("sponsor.minimum.rows", 1000);
        if (data.rows < minimum
                || data.nonstandardRatings > data.rows / 40
                || data.organisations.values().stream().noneMatch(Organisation::aSkilled)) {
            throw new IOException("Sponsor file failed the minimum coverage or rating checks");
        }
        return db.transaction(c -> accept(c, file, data));
    }

    private record Old(
            long id, String key, String name, String town, String county, Set<Pair> pairs) {}

    private Outcome accept(Connection c, Official.FileRef file, Readout data) throws SQLException {
        var previous =
                one(
                        c,
                        "SELECT * FROM sponsor_snapshots WHERE valid=1 ORDER BY published_on DESC,file_id DESC LIMIT 1");
        String day = file.day();
        Long before = previous == null ? null : id(previous, "file_id");
        if (previous != null) {
            if (before == file.id()) {
                return new Outcome(false, data.rows, "Source file already applied");
            }
            if (day.compareTo(str(previous, "published_on")) <= 0) {
                throw new IllegalArgumentException(
                        "Register revision is not newer than the active snapshot");
            }
            double minRatio = 1 - db.config.integer("sponsor.max.drop.percent", 3) / 100.0;
            if (data.rows < id(previous, "rows_count") * minRatio
                    || data.organisations.size() < id(previous, "roster_count") * minRatio) {
                throw new IllegalArgumentException(
                        "Register size fell beyond the data-quality tolerance. Review the archived file.");
            }
        }
        long skilled = 0, a = 0;
        Map<String, Long> ratings = new TreeMap<>(), routes = new TreeMap<>();
        for (var org : data.organisations.values()) {
            if (org.skilled()) skilled++;
            if (org.aSkilled()) a++;
            org.ratings().forEach(x -> ratings.merge(x, 1L, Long::sum));
            org.routes().forEach(x -> routes.merge(x, 1L, Long::sum));
        }
        if (previous != null) {
            double permitted = 1 - db.config.integer("sponsor.max.drop.percent", 3) / 100.0;
            if (skilled < id(previous, "skilled_count") * permitted
                    || a < id(previous, "a_skilled_count") * permitted) {
                throw new IllegalArgumentException(
                        "Skilled Worker coverage fell unexpectedly. No changes applied.");
            }
        }
        boolean changed =
                previous == null || !data.fingerprint.equals(str(previous, "fingerprint"));
        if (changed) {
            reconcile(c, file, data.organisations, previous == null);
            var check =
                    one(
                            c,
                            "SELECT COUNT(*) AS total,SUM(skilled_worker) AS skilled,SUM(a_worker) AS eligible"
                                    + " FROM sponsor_roster WHERE end_on IS NULL");
            if (id(check, "total") != data.organisations.size()
                    || id(check, "skilled") != skilled
                    || id(check, "eligible") != a
                    || number(c, "SELECT COUNT(*) FROM sponsor_records WHERE end_on IS NULL")
                            != data.rows - data.duplicates) {
                throw new IllegalArgumentException(
                        "Roster integrity check failed. No changes applied.");
            }
        }
        update(
                c,
                "INSERT INTO sponsor_snapshots VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                file.id(),
                day,
                before,
                previous == null ? 1 : 0,
                1,
                data.fingerprint,
                data.rows,
                data.organisations.size(),
                skilled,
                a,
                encode(ratings),
                encode(routes),
                encode(
                        object(
                                "town",
                                data.missingTown,
                                "county",
                                data.missingCounty,
                                "duplicateRouteRecords",
                                data.duplicates)),
                now());
        update(
                c,
                "UPDATE source_files SET status='PROCESSED',records_count=? WHERE id=?",
                data.rows,
                file.id());
        return new Outcome(
                changed,
                data.rows,
                previous == null
                        ? "First observed baseline. Entry and exit totals are unavailable."
                        : changed
                                ? "Validated register snapshot and changes applied"
                                : "New publication with identical sponsor content");
    }

    private void reconcile(
            Connection c,
            Official.FileRef file,
            Map<String, Organisation> incoming,
            boolean baseline)
            throws SQLException {
        Map<String, Old> active = new HashMap<>();
        Map<String, Long> known = new HashMap<>();
        Map<Long, Old> byId = new HashMap<>();
        if (!baseline) {
            try (var st =
                            prepare(
                                    c,
                                    """
                    SELECT o.id,o.identity_key,o.name,o.town,o.county,s.org_id AS active_id
                    FROM organisations o LEFT JOIN sponsor_roster s ON s.org_id=o.id AND s.end_on IS NULL
                    """);
                    var rs = st.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong("id");
                    String key = rs.getString("identity_key");
                    known.put(key, id);
                    if (rs.getObject("active_id") == null) continue;
                    var old =
                            new Old(
                                    id,
                                    key,
                                    rs.getString("name"),
                                    rs.getString("town"),
                                    rs.getString("county"),
                                    new TreeSet<>());
                    active.put(key, old);
                    byId.put(id, old);
                }
            }
            try (var st =
                            prepare(
                                    c,
                                    "SELECT org_id,rating,route_name FROM sponsor_records WHERE end_on IS NULL");
                    var rs = st.executeQuery()) {
                while (rs.next()) {
                    byId.get(rs.getLong(1)).pairs.add(new Pair(rs.getString(2), rs.getString(3)));
                }
            }
        }
        Set<String> newKeys = new HashSet<>();
        try (var st =
                c.prepareStatement(
                        db.ignore()
                                + " INTO organisations(identity_key,name,search_name,town,county,town_key,county_key,first_seen) VALUES (?,?,?,?,?,?,?,?)")) {
            int pending = 0;
            for (var entry : incoming.entrySet()) {
                if (!known.containsKey(entry.getKey())) {
                    Organisation o = entry.getValue();
                    newKeys.add(entry.getKey());
                    bind(
                            st,
                            entry.getKey(),
                            o.name,
                            Text.norm(o.name),
                            o.town,
                            o.county,
                            Text.key(o.town),
                            Text.key(o.county),
                            file.day());
                    st.addBatch();
                    if (++pending % 1000 == 0) st.executeBatch();
                }
            }
            st.executeBatch();
        }
        if (!newKeys.isEmpty()) {
            try (var st =
                            prepare(
                                    c,
                                    "SELECT id,identity_key FROM organisations WHERE first_seen=?",
                                    file.day());
                    var rs = st.executeQuery()) {
                while (rs.next()) known.put(rs.getString(2), rs.getLong(1));
            }
        }
        try (var startRoster =
                        c.prepareStatement("INSERT INTO sponsor_roster VALUES (?,?,NULL,?,?,?,?)");
                var endRoster =
                        c.prepareStatement(
                                "UPDATE sponsor_roster SET end_on=? WHERE org_id=? AND end_on IS NULL");
                var startPair =
                        c.prepareStatement("INSERT INTO sponsor_records VALUES (?,?,?,NULL,?,?)");
                var endPair =
                        c.prepareStatement(
                                "UPDATE sponsor_records SET end_on=? WHERE org_id=? AND record_key=? AND end_on IS NULL");
                var events =
                        c.prepareStatement(
                                """
                     INSERT INTO sponsor_status_history(org_id,other_org_id,file_id,event_on,event_type,before_json,after_json,town,county)
                     VALUES (?,?,?,?,?,?,?,?,?)
                     """)) {
            // Close the previous version before inserting its successor in the same batch.
            var statements = List.of(endRoster, endPair, startRoster, startPair, events);
            Map<String, List<Old>> removed = new HashMap<>();
            Map<String, List<Organisation>> added = new HashMap<>();
            int pending = 0;
            for (var entry : incoming.entrySet()) {
                String key = entry.getKey();
                Organisation org = entry.getValue();
                long id = known.get(key);
                Old old = active.remove(key);
                if (old != null && org.pairs.equals(old.pairs)) continue;
                if (old != null) batch(endRoster, file.day(), id);
                batch(
                        startRoster,
                        id,
                        file.day(),
                        org.skilled() ? 1 : 0,
                        org.aSkilled() ? 1 : 0,
                        encode(org.ratings()),
                        encode(org.routes()));
                Set<Pair> before = old == null ? Set.of() : old.pairs;
                for (Pair pair : before) {
                    if (!org.pairs.contains(pair)) batch(endPair, file.day(), id, hash(pair.key()));
                }
                for (Pair pair : org.pairs) {
                    if (!before.contains(pair)) {
                        batch(startPair, id, hash(pair.key()), file.day(), pair.rating, pair.route);
                    }
                }
                if (!baseline && old == null) {
                    event(
                            events,
                            id,
                            null,
                            file,
                            newKeys.contains(key) ? "ENTRY" : "REENTRY",
                            null,
                            org.pairs,
                            org.town,
                            org.county);
                    added.computeIfAbsent(Text.key(org.name), ignored -> new ArrayList<>())
                            .add(org);
                } else if (old != null) {
                    Set<String> changes = difference(before, org.pairs);
                    for (String change : changes) {
                        event(
                                events,
                                id,
                                null,
                                file,
                                change,
                                before,
                                org.pairs,
                                org.town,
                                org.county);
                    }
                }
                if (++pending % 700 == 0) {
                    for (var statement : statements) statement.executeBatch();
                }
            }
            if (!baseline
                    && active.size()
                            > Math.max(
                                    5,
                                    Math.ceil(
                                            incoming.size()
                                                    * db.config.integer(
                                                            "sponsor.max.exits.percent", 2)
                                                    / 100.0))) {
                throw new IllegalArgumentException(
                        "Exceptional number of absences. Verify the file before import.");
            }
            for (Old old : active.values()) {
                batch(endRoster, file.day(), old.id);
                for (Pair pair : old.pairs) batch(endPair, file.day(), old.id, hash(pair.key()));
                event(events, old.id, null, file, "EXIT", old.pairs, null, old.town, old.county);
                removed.computeIfAbsent(Text.key(old.name), ignored -> new ArrayList<>()).add(old);
                if (++pending % 700 == 0) {
                    for (var statement : statements) statement.executeBatch();
                }
            }
            for (var entry : removed.entrySet()) {
                var newPlaces = added.get(entry.getKey());
                if (entry.getValue().size() != 1 || newPlaces == null || newPlaces.size() != 1) {
                    continue;
                }
                Old old = entry.getValue().getFirst();
                var org = newPlaces.getFirst();
                if (old.pairs.equals(org.pairs)) {
                    event(
                            events,
                            known.get(org.identity()),
                            old.id,
                            file,
                            "LOCATION_REVIEW",
                            object("town", old.town, "county", old.county),
                            object("town", org.town, "county", org.county),
                            org.town,
                            org.county);
                }
            }
            for (var statement : statements) statement.executeBatch();
        }
    }

    public static Set<String> difference(Set<Pair> before, Set<Pair> after) {
        Set<String> events = new TreeSet<>();
        boolean grew = false, shrank = false;
        for (Pair pair : before) {
            if (pair.rating.equals(A)
                    && after.contains(new Pair(B, pair.route))
                    && !after.contains(pair)
                    && !before.contains(new Pair(B, pair.route))) {
                events.add("A_TO_B");
            }
            if (pair.rating.equals(B)
                    && after.contains(new Pair(A, pair.route))
                    && !after.contains(pair)
                    && !before.contains(new Pair(A, pair.route))) {
                events.add("B_TO_A");
            }
            shrank |= !after.contains(pair);
        }
        for (Pair pair : after) grew |= !before.contains(pair);
        boolean oldSkilled = before.stream().anyMatch(pair -> pair.route.equals(SKILLED));
        boolean newSkilled = after.stream().anyMatch(pair -> pair.route.equals(SKILLED));
        if (oldSkilled != newSkilled) events.add(newSkilled ? "SKILLED_ADDED" : "SKILLED_REMOVED");
        if (!before.equals(after) && events.isEmpty() && (grew || shrank)) {
            events.add(
                    labels(before, true).equals(labels(after, true))
                            ? "ROUTES_CHANGED"
                            : "RATING_CHANGED");
        }
        return events;
    }

    private static void event(
            PreparedStatement st,
            long id,
            Long other,
            Official.FileRef file,
            String event,
            Object from,
            Object to,
            String town,
            String county)
            throws SQLException {
        batch(
                st,
                id,
                other,
                file.id(),
                file.day(),
                event,
                from == null ? null : encode(from),
                to == null ? null : encode(to),
                town,
                county);
    }

    public static void batch(PreparedStatement st, Object... values) throws SQLException {
        bind(st, values);
        st.addBatch();
    }
}
