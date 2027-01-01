package uk.employment.radar.service;

import com.fasterxml.jackson.core.type.TypeReference;
import uk.employment.radar.model.Db;
import uk.employment.radar.model.Text;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

import static uk.employment.radar.model.Db.*;

public final class Segments {
    private final EmployerAnalysis analysis;
    private final Market market;
    private static final TypeReference<Map<String, String>> CODES = new TypeReference<>() {};

    public Segments(Db db) {
        analysis = new EmployerAnalysis(db);
        market = new Market(db);
    }

    public Map<String, Object> breakdown(
            Connection c,
            Market.View view,
            Market.Filter filter,
            String field,
            int threshold,
            String from)
            throws SQLException {
        boolean byIndustry = field.equals("sic");
        var groups =
                byIndustry
                        ? market.sectors(c, view, filter, 1500)
                        : market.places(c, view, filter, field, 500);
        var data = analysis.load(c, view, filter, "ANY", "ANY");
        Map<String, Distribution> stats = new HashMap<>();
        Map<String, Set<String>> codes = new HashMap<>();
        if (byIndustry && filter.multi()) {
            var all =
                    data.employers().stream()
                            .map(EmployerAnalysis.Employer::number)
                            .distinct()
                            .toList();
            for (int i = 0; i < all.size(); i += 600) {
                var batch = all.subList(i, Math.min(i + 600, all.size()));
                List<Object> args = new ArrayList<>(batch);
                args.add(view.day());
                args.add(view.day());
                for (var row :
                        rows(
                                c,
                                "SELECT company_number,sic_json FROM company_profile_history WHERE company_number IN ("
                                        + marks(batch.size())
                                        + ") AND start_on<=? AND (end_on IS NULL OR end_on>?)",
                                args.toArray())) {
                    codes.put(
                            str(row, "company_number"),
                            decode(str(row, "sic_json"), CODES).keySet());
                }
            }
        }
        for (var e : data.employers()) {
            String category =
                    switch (field) {
                        case "sic" -> e.sic();
                        case "town" -> Text.key(e.town());
                        default -> Text.key(e.county());
                    };
            if (category == null || category.isEmpty()) {
                category = byIndustry ? "Unknown" : "unknown";
            }
            Set<String> keys = codes.get(e.number());
            if (keys == null || keys.isEmpty()) keys = Set.of(category);
            for (String key : keys) {
                stats.computeIfAbsent(key, k -> new Distribution()).add(e, threshold);
            }
        }
        var historical =
                filter.filtered() || (filter.multi() && byIndustry)
                        ? List.<Map<String, Object>>of()
                        : market.rollups(
                                c,
                                byIndustry ? "industry_metrics" : "geographic_metrics",
                                from,
                                view.day(),
                                field);
        boolean changes = id(view.snapshot(), "first_snapshot") == 0;
        Map<String, Map<String, Object>> flows = new HashMap<>();
        if (changes && byIndustry && !filter.filtered() && !filter.multi()) {
            for (var movement :
                    rows(
                            c,
                            "SELECT sic,additions,exits FROM industry_metrics WHERE observed_on=?",
                            view.sourceDay())) {
                flows.put(str(movement, "sic"), movement);
            }
        }
        for (var row : groups) {
            String key = str(row, byIndustry ? "code" : "place");
            if (row.get("payload") != null) {
                var summary =
                        decode(str(row, "payload"), new TypeReference<Map<String, Object>>() {});
                for (String k : List.of("matched", "legal_entities")) row.put(k, summary.get(k));
                row.remove("payload");
            }
            var group = stats.getOrDefault(key, new Distribution());
            row.put("financial", group.financial);
            row.put("high", group.high);
            row.put("disclosed", group.pay.size());
            row.put("median_wage", median(group.pay));
            row.put("revenue_growth", median(group.growth));
            row.put("employee_bands", group.bands);
            if (byIndustry) {
                var movement = flows.get(key);
                if (movement != null
                        && movement.get("additions") != null
                        && movement.get("exits") != null) {
                    long netChange = id(movement, "additions") - id(movement, "exits");
                    long previousPopulation = id(row, "population") - netChange;
                    row.put("additions", movement.get("additions"));
                    row.put("exits", movement.get("exits"));
                    row.put(
                            "growth_rate",
                            previousPopulation > 0 ? (double) netChange / previousPopulation : null);
                }
            } else if (!changes || filter.filtered()) {
                row.put("additions", null);
                row.put("exits", null);
            } else {
                row.putIfAbsent("additions", 0);
                row.putIfAbsent("exits", 0);
            }
        }
        Map<String, Object> result =
                object(
                        "available",
                        true,
                        "rows",
                        byIndustry ? groups : groups.stream().limit(500).toList(),
                        "series",
                        historical,
                        "dimension",
                        field,
                        "snapshotOn",
                        view.sourceDay());
        if (byIndustry) {
            String day = filter.multi() ? null : Market.rollupDay(c, view, filter);
            var cache =
                    day == null
                            ? null
                            : one(
                                    c,
                                    "SELECT payload FROM industry_locations WHERE observed_on=?",
                                    day);
            result.put(
                    "cross",
                    cache == null
                            ? market.cross(c, view, filter)
                            : decode(
                                    str(cache, "payload"),
                                    new TypeReference<List<Map<String, Object>>>() {}));
        }
        return result;
    }

    private static final class Distribution {
        long financial, high;
        final List<Double> pay = new ArrayList<>(), growth = new ArrayList<>();
        final Map<String, Long> bands = new LinkedHashMap<>();

        void add(EmployerAnalysis.Employer e, int threshold) {
            if (e.current().metrics().keySet().stream()
                    .anyMatch(EmployerAnalysis.FINANCE_KEYS::contains)) {
                financial++;
            }
            if (e.salary() != null) {
                pay.add(e.salary().wage());
                if (e.salary().wage() > threshold) high++;
            }
            Double headcount = e.current().value("employees");
            if (headcount != null) {
                bands.merge(
                        headcount < 10
                                ? "0–9"
                                : headcount < 50
                                        ? "10–49"
                                        : headcount < 250
                                                ? "50–249"
                                                : headcount < 1000 ? "250–999" : "1,000+",
                        1L,
                        Long::sum);
            }
            if (e.growth().containsKey("revenue")) growth.add(e.growth().get("revenue"));
        }
    }

    private static Double median(List<Double> values) {
        if (values.isEmpty()) return null;
        values.sort(Double::compareTo);
        int middle = values.size() / 2;
        return (values.get(middle) + values.get((values.size() - 1) / 2)) / 2;
    }

    public Map<String, Object> risks(
            Connection c, Market.View view, Market.Filter filter, String type) throws SQLException {
        var cohort = Market.scope(view, filter);
        List<Object> args = new ArrayList<>(cohort.args());
        String extra = " AND e.opened_on<=? AND (e.closed_on IS NULL OR e.closed_on>?)";
        args.add(view.day());
        args.add(view.day());
        if (type != null && !type.isBlank()) {
            extra += " AND e.risk_type=?";
            args.add(type);
        }
        String from =
                cohort.sql().replace("WHERE 1=1", "JOIN risk_events e ON e.org_id=o.id WHERE 1=1")
                        + extra;
        var distribution =
                rows(
                        c,
                        "SELECT e.risk_type,COUNT(*) AS value "
                                + from
                                + " GROUP BY e.risk_type ORDER BY value DESC",
                        args.toArray());
        var sectors =
                rows(
                        c,
                        "SELECT COALESCE(NULLIF(o.sic,''),'Unknown') AS code,COUNT(*) AS value "
                                + from
                                + " GROUP BY COALESCE(NULLIF(o.sic,''),'Unknown') ORDER BY value DESC LIMIT 40",
                        args.toArray());
        var dates =
                rows(
                        c,
                        "SELECT e.opened_on AS day,e.risk_type,COUNT(*) AS value "
                                + from
                                + " GROUP BY e.opened_on,e.risk_type ORDER BY e.opened_on DESC LIMIT 600",
                        args.toArray());
        long total = distribution.stream().mapToLong(row -> id(row, "value")).sum();
        args.add(filter.limit());
        args.add((long) (filter.page() - 1) * filter.limit());
        var list =
                rows(
                        c,
                        "SELECT e.id,e.org_id,e.risk_type,e.opened_on,e.evidence_json,o.name,o.town,o.sic "
                                + from
                                + " ORDER BY e.opened_on DESC,e.id DESC LIMIT ? OFFSET ?",
                        args.toArray());
        return object(
                "available",
                true,
                "distribution",
                distribution,
                "industries",
                sectors,
                "total",
                total,
                "rows",
                list,
                "page",
                filter.page(),
                "limit",
                filter.limit(),
                "openings",
                dates,
                "series",
                filter.filtered() || type != null
                        ? List.of()
                        : market.riskHistory(c, view, filter));
    }
}
