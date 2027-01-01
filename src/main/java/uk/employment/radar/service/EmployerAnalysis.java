package uk.employment.radar.service;

import uk.employment.radar.model.Db;
import uk.employment.radar.source.AccountsParser;

import java.sql.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;

import static uk.employment.radar.model.Db.*;

public final class EmployerAnalysis {
    public static final String VERSION = "employer-1";
    public static final List<String> DIMENSIONS =
            List.of("salary", "growth", "stability", "size", "sponsorship");
    public static final List<Double> DEFAULT_WEIGHTS = List.of(40., 25., 20., 10., 5.);
    static final List<String> FINANCE_KEYS =
            List.of(
                    "revenue",
                    "assets",
                    "net_profit",
                    "gross_profit",
                    "operating_profit",
                    "pre_tax_profit",
                    "fixed_assets",
                    "current_assets",
                    "liabilities",
                    "current_liabilities",
                    "noncurrent_liabilities",
                    "cash",
                    "net_assets",
                    "equity");
    private static final List<String> GROWTH_KEYS =
            List.of(
                    "revenue",
                    "net_profit",
                    "employees",
                    "wages",
                    "cash",
                    "net_assets",
                    "liabilities");
    private static final int[] BANDS = {30_000, 40_000, 50_000, 54_700, 70_000, 100_000};
    private final Market market;

    public EmployerAnalysis(Db db) {
        market = new Market(db);
    }

    public record Report(
            long id,
            String start,
            String end,
            String filed,
            String available,
            String currency,
            String scope,
            String document,
            boolean primary,
            Double wage,
            Map<String, Double> metrics) {
        Double value(String name) {
            return metrics.get(name);
        }
    }

    public record Employer(
            long id,
            String name,
            String number,
            String town,
            String county,
            String sic,
            String industry,
            String since,
            String accountsDue,
            String confirmationDue,
            String companyStatus,
            Report current,
            Report prior,
            Report salary,
            Map<String, Double> growth) {}

    public record Data(List<Employer> employers, long total) {}

    public Data load(
            Connection c, Market.View view, Market.Filter filter, String currency, String scope)
            throws SQLException {
        var cohort = Market.scope(view, filter);
        long total =
                filter.filtered()
                        ? number(c, "SELECT COUNT(*) " + cohort.sql(), cohort.params())
                        : id(
                                view.snapshot(),
                                switch (filter.scope()) {
                                    case "all" -> "roster_count";
                                    case "skilled" -> "skilled_count";
                                    default -> "a_skilled_count";
                                });
        List<Object> parameters = cohort.paramsList(view.day());
        StringBuilder rules = new StringBuilder();
        if (!currency.equals("ANY")) {
            rules.append(" AND f.currency=?");
            parameters.add(currency);
        }
        if (!scope.equals("ANY")) {
            rules.append(" AND f.scope=?");
            parameters.add(scope);
        }
        String join =
                """
                WITH eligible AS (
                  SELECT o.id,o.name,o.town,o.county,o.company_number,o.sic,o.sic_title,o.start_on,
                   o.company_status,o.accounts_due,o.confirmation_due
                  %s AND o.company_number IS NOT NULL
                ), filed AS (
                  SELECT f.id,f.company_number,f.period_start,f.period_end,f.filed_on,f.available_on,f.currency,f.scope,f.document_sha,f.reporting_role,
                    s.average_wage,
                    DENSE_RANK() OVER (PARTITION BY f.company_number,f.currency,f.scope ORDER BY f.period_end DESC) AS periods,
                    ROW_NUMBER() OVER (PARTITION BY f.company_number,f.currency,f.scope,f.period_end
                     ORDER BY CASE WHEN f.reporting_role='PRIMARY' THEN 0 ELSE 1 END,f.available_on DESC,
                        COALESCE(f.revision,'') DESC,f.parser_version DESC, f.id DESC) AS latest
                  FROM financial_reports f JOIN source_files p ON p.id=f.file_id LEFT JOIN salary_metrics s ON s.report_id=f.id
                  WHERE p.status='PROCESSED' AND f.available_on<=? AND f.company_number IN (SELECT company_number FROM eligible) %s
                )
                SELECT e.id AS org_id,e.name,e.town,e.county,e.sic,e.sic_title,e.start_on,e.company_status,e.accounts_due,e.confirmation_due,
                 f.*,m.*
                FROM eligible e JOIN filed f ON e.company_number=f.company_number JOIN financial_metrics m ON m.report_id=f.id
                WHERE f.latest=1 AND f.periods<=5
                ORDER BY e.id,f.period_end DESC,
                 CASE WHEN f.scope='ENTITY' THEN 0 WHEN f.scope='GROUP' THEN 1 ELSE 2 END,
                 CASE WHEN f.currency='GBP' THEN 0 ELSE 1 END,f.available_on DESC,f.id DESC
                """
                        .formatted(cohort.sql(), rules);
        List<Employer> employers = new ArrayList<>();
        try (var st = prepare(c, join, parameters.toArray());
                var rs = st.executeQuery()) {
            Employer current = null;
            List<Report> reports = new ArrayList<>();
            var earliestWagePeriodEnd = LocalDate.parse(view.day()).minusYears(3).toString();
            while (rs.next()) {
                long id = rs.getLong("org_id");
                if (current == null || current.id != id) {
                    if (current != null) {
                        employers.add(assemble(current, reports, earliestWagePeriodEnd));
                    }
                    reports = new ArrayList<>();
                    current =
                            new Employer(
                                    id,
                                    rs.getString("name"),
                                    rs.getString("company_number"),
                                    rs.getString("town"),
                                    rs.getString("county"),
                                    rs.getString("sic"),
                                    rs.getString("sic_title"),
                                    rs.getString("start_on"),
                                    rs.getString("accounts_due"),
                                    rs.getString("confirmation_due"),
                                    rs.getString("company_status"),
                                    null,
                                    null,
                                    null,
                                    Map.of());
                }
                reports.add(report(rs));
            }
            if (current != null) employers.add(assemble(current, reports, earliestWagePeriodEnd));
        }
        return new Data(employers, total);
    }

    private static Report report(ResultSet rs) throws SQLException {
        var values = new LinkedHashMap<String, Double>();
        for (String key : AccountsParser.METRICS) {
            double numeric = rs.getDouble(key);
            if (!rs.wasNull()) values.put(key, numeric);
        }
        double averageWageGbp = rs.getDouble("average_wage");
        boolean missingWage = rs.wasNull();
        return new Report(
                rs.getLong("report_id"),
                rs.getString("period_start"),
                rs.getString("period_end"),
                rs.getString("filed_on"),
                rs.getString("available_on"),
                rs.getString("currency"),
                rs.getString("scope"),
                rs.getString("document_sha"),
                rs.getString("reporting_role").equals("PRIMARY"),
                missingWage ? null : averageWageGbp,
                values);
    }

    private static Employer assemble(
            Employer employer, List<Report> reports, String earliestWagePeriodEnd) {
        Report primary =
                reports.stream().filter(Report::primary).findFirst().orElse(reports.getFirst());
        Report wage =
                reports.stream()
                        .filter(r -> r.wage != null && r.end.compareTo(earliestWagePeriodEnd) >= 0)
                        .findFirst()
                        .orElse(null);
        Report previous =
                reports.stream().filter(r -> comparable(primary, r)).findFirst().orElse(null);
        Map<String, Double> growth = new LinkedHashMap<>();
        for (String metric : GROWTH_KEYS) {
            Double change =
                    previous == null ? null : growth(primary.value(metric), previous.value(metric));
            if (change != null) growth.put(metric, change);
            if (previous != null && primary.value(metric) != null && previous.value(metric) != null) {
                growth.put(metric + "_delta", primary.value(metric) - previous.value(metric));
            }
        }
        return new Employer(
                employer.id,
                employer.name,
                employer.number,
                employer.town,
                employer.county,
                employer.sic,
                employer.industry,
                employer.since,
                employer.accountsDue,
                employer.confirmationDue,
                employer.companyStatus,
                primary,
                previous,
                wage,
                growth);
    }

    public static boolean comparable(Report current, Report previous) {
        if (current == null
                || previous == null
                || !current.scope.equals(previous.scope)
                || (current.scope.equals("UNCLASSIFIED")
                        && !current.document.equals(previous.document))
                || current.currency.equals("XXX")
                || !current.currency.equals(previous.currency)
                || !AccountsParser.annual(current.start, current.end)
                || !AccountsParser.annual(previous.start, previous.end)
                || previous.end.compareTo(current.start) >= 0) {
            return false;
        }
        long gap =
                ChronoUnit.DAYS.between(
                        LocalDate.parse(previous.end), LocalDate.parse(current.start));
        return gap >= 1 && gap <= 35;
    }

    public static Double growth(Double current, Double previous) {
        return current == null || previous == null || previous == 0
                ? null
                : (current - previous) / Math.abs(previous);
    }

    public static Map<String, Object> point(Employer e) {
        Report latest = e.current;
        var output =
                object(
                        "id",
                        e.id,
                        "name",
                        e.name,
                        "company_number",
                        e.number,
                        "town",
                        e.town,
                        "county",
                        e.county,
                        "sic",
                        e.sic == null || e.sic.isEmpty() ? "Unknown" : e.sic,
                        "industry",
                        e.industry == null ? "Unknown" : e.industry,
                        "average_wage",
                        e.salary == null ? null : e.salary.wage,
                        "wage_employees",
                        e.salary == null ? null : e.salary.value("employees"),
                        "wage_end",
                        e.salary == null ? null : e.salary.end,
                        "wage_scope",
                        e.salary == null ? null : e.salary.scope,
                        "wage_report_id",
                        e.salary == null ? null : e.salary.id,
                        "wage_revenue",
                        e.salary == null ? null : e.salary.value("revenue"),
                        "report_id",
                        latest.id,
                        "period_end",
                        latest.end,
                        "period_start",
                        latest.start,
                        "scope",
                        latest.scope,
                        "currency",
                        latest.currency,
                        "available_on",
                        latest.available,
                        "filed_on",
                        latest.filed);
        output.putAll(latest.metrics);
        output.put("margin", divide(latest.value("net_profit"), latest.value("revenue")));
        output.put(
                "revenue_per_worker", divide(latest.value("revenue"), latest.value("employees")));
        output.put(
                "profit_per_worker", divide(latest.value("net_profit"), latest.value("employees")));
        for (var entry : e.growth.entrySet()) {
            output.put(
                    entry.getKey().endsWith("_delta") ? entry.getKey() : entry.getKey() + "_growth",
                    entry.getValue());
        }
        return output;
    }

    private static Double divide(Double dividend, Double divisor) {
        if (dividend == null || divisor == null || divisor <= 0) {
            return null;
        }
        return dividend / divisor;
    }

    private static void bump(Map<String, Long> counts, String key) {
        counts.merge(key, 1L, Long::sum);
    }

    private static List<Map<String, Object>> salaryGroups(
            List<Employer> employers,
            Function<Employer, String> key,
            Function<Employer, String> label,
            int threshold) {
        Map<String, List<Employer>> groups = new HashMap<>();
        for (var employer : employers) {
            if (employer.salary != null) {
                groups.computeIfAbsent(key.apply(employer), ignored -> new ArrayList<>())
                        .add(employer);
            }
        }
        return groups.entrySet().stream()
                .sorted(
                        Comparator.<Map.Entry<String, List<Employer>>>comparingInt(
                                        x -> x.getValue().size())
                                .reversed()
                                .thenComparing(Map.Entry::getKey))
                .limit(35)
                .map(
                        entry -> {
                            var people = entry.getValue();
                            var wages = people.stream().map(p -> p.salary.wage).sorted().toList();
                            return object(
                                    "code",
                                    entry.getKey(),
                                    "label",
                                    label.apply(people.getFirst()),
                                    "disclosed",
                                    wages.size(),
                                    "median",
                                    quantile(wages, .5),
                                    "over",
                                    wages.stream().filter(p -> p > threshold).count());
                        })
                .toList();
    }

    private static String known(String value) {
        if (value == null || value.isBlank()) {
            return "Unknown";
        }
        return value;
    }

    public Map<String, Object> salary(
            Connection c, Market.View view, Market.Filter filter, int threshold)
            throws SQLException {
        if (!view.available()) return Market.empty(view);
        var data = load(c, view, filter, "GBP", "ANY");
        long[] histogram = new long[7];
        long employersWithWages = 0;
        List<Employer> above = new ArrayList<>();
        List<Employer> disclosed = new ArrayList<>();
        for (var e : data.employers) {
            if (e.salary == null) continue;
            double averageWageGbp = e.salary.wage;
            int band = 0;
            // Equality advances to the next band only at the first three GBP cutoffs.
            while (band < 6
                    && (band < 3
                            ? averageWageGbp >= BANDS[band]
                            : averageWageGbp > BANDS[band])) {
                band++;
            }
            histogram[band]++;
            employersWithWages++;
            disclosed.add(e);
            if (averageWageGbp > threshold) above.add(e);
        }
        above.sort(
                Comparator.<Employer>comparingDouble(x -> x.salary.wage)
                        .reversed()
                        .thenComparing(Employer::name)
                        .thenComparingLong(Employer::id));
        List<Map<String, Object>> list =
                above.stream()
                        .skip((long) (filter.page() - 1) * filter.limit())
                        .limit(filter.limit())
                        .map(EmployerAnalysis::point)
                        .toList();
        var sensitivity = new TreeMap<Integer, Long>();
        for (int cut : List.of(30000, 40000, 50000, 54700, 70000, 100000, threshold)) {
            sensitivity.put(cut, disclosed.stream().filter(e -> e.salary.wage > cut).count());
        }
        var trends = new ArrayList<Map<String, Object>>();
        if (!filter.filtered() && filter.scope().equals("a")) {
            var type = new com.fasterxml.jackson.core.type.TypeReference<List<Double>>() {};
            for (var row :
                    rows(
                            c,
                            "SELECT observed_on AS day,distribution FROM wage_distributions"
                                    + " WHERE observed_on BETWEEN ? AND ? ORDER BY observed_on",
                            filter.start() == null ? "2013-01-01" : filter.start(),
                            view.day())) {
                var distribution = decode(str(row, "distribution"), type);
                trends.add(
                        object(
                                "day",
                                str(row, "day"),
                                "over",
                                distribution.stream().filter(value -> value > threshold).count(),
                                "disclosed",
                                distribution.size()));
            }
        }
        return object(
                "available",
                true,
                "threshold",
                threshold,
                "total",
                data.total,
                "covered",
                employersWithWages,
                "over",
                above.size(),
                "unknown",
                data.total - employersWithWages,
                "bins",
                histogram,
                "sensitivity",
                sensitivity,
                "rows",
                list,
                "page",
                filter.page(),
                "limit",
                filter.limit(),
                "points",
                Market.sample(disclosed, 2200).stream().map(EmployerAnalysis::point).toList(),
                "industry",
                salaryGroups(disclosed, e -> known(e.sic), e -> known(e.industry), threshold),
                "geography",
                salaryGroups(
                        disclosed,
                        e -> known(e.county).toLowerCase(Locale.ROOT),
                        e -> known(e.county),
                        threshold),
                "history",
                filter.filtered() ? List.of() : trends);
    }

    public Map<String, Object> financial(
            Connection c, Market.View view, Market.Filter filter, String unit, String scope)
            throws SQLException {
        if (!view.available()) return Market.empty(view);
        var data = load(c, view, filter, unit, scope);
        Map<String, Long> ages = new LinkedHashMap<>(), employeeSizes = new LinkedHashMap<>();
        Map<String, Map<String, Double>> distributions = new LinkedHashMap<>();
        List<Employer> financial = new ArrayList<>(), growing = new ArrayList<>();
        long withEmployees = 0;
        for (var employer : data.employers) {
            Report r = employer.current;
            if (r.metrics.keySet().stream().anyMatch(FINANCE_KEYS::contains)) {
                financial.add(employer);
                long days =
                        ChronoUnit.DAYS.between(
                                LocalDate.parse(r.end), LocalDate.parse(view.day()));
                bump(
                        ages,
                        days < 365
                                ? "Under one year"
                                : days < 730
                                        ? "One to two years"
                                        : days < 1095 ? "Two to three years" : "Over three years");
            }
            if (r.value("employees") != null) {
                double headcount = r.value("employees");
                bump(
                        employeeSizes,
                        headcount < 10
                                ? "0–9"
                                : headcount < 50
                                        ? "10–49"
                                        : headcount < 250
                                                ? "50–249"
                                                : headcount < 1000 ? "250–999" : "1,000+");
                withEmployees++;
            }
            if (!employer.growth.isEmpty()) growing.add(employer);
        }
        for (String metric : FINANCE_KEYS) {
            var values =
                    financial.stream()
                            .map(e -> e.current.value(metric))
                            .filter(Objects::nonNull)
                            .sorted()
                            .toList();
            if (!values.isEmpty()) distributions.put(metric, objectNumbers(values));
        }
        var top =
                growing.stream()
                        .filter(e -> e.growth.get("revenue") != null)
                        .sorted(
                                Comparator.<Employer>comparingDouble(e -> e.growth.get("revenue"))
                                        .reversed()
                                        .thenComparingLong(Employer::id))
                        .limit(25)
                        .map(EmployerAnalysis::point)
                        .toList();
        var segments = new HashMap<String, List<Employer>>();
        for (var e : growing) segments.computeIfAbsent(known(e.sic), k -> new ArrayList<>()).add(e);
        List<Map<String, Object>> industry =
                segments.entrySet().stream()
                        .sorted(
                                Comparator.<Map.Entry<String, List<Employer>>>comparingInt(
                                                x -> x.getValue().size())
                                        .reversed())
                        .limit(35)
                        .map(
                                segment -> {
                                    Map<String, Object> record =
                                            object(
                                                    "code",
                                                    segment.getKey(),
                                                    "label",
                                                    known(segment.getValue().getFirst().industry),
                                                    "count",
                                                    segment.getValue().size());
                                    for (String key : GROWTH_KEYS) {
                                        var values =
                                                segment.getValue().stream()
                                                        .map(e -> e.growth.get(key))
                                                        .filter(Objects::nonNull)
                                                        .sorted()
                                                        .toList();
                                        record.put(
                                                key,
                                                values.isEmpty() ? null : quantile(values, .5));
                                    }
                                    return record;
                                })
                        .toList();
        return object(
                "available",
                true,
                "total",
                data.total,
                "financial",
                financial.size(),
                "employees",
                withEmployees,
                "comparable",
                growing.size(),
                "ages",
                ages,
                "employeeSizes",
                employeeSizes,
                "distributions",
                distributions,
                "growthTop",
                top,
                "points",
                Market.sample(data.employers, 900).stream().map(EmployerAnalysis::point).toList(),
                "growth",
                Market.sample(growing, 600).stream().map(EmployerAnalysis::point).toList(),
                "industry",
                industry);
    }

    private static Map<String, Double> objectNumbers(List<Double> values) {
        return Map.of(
                "min",
                values.getFirst(),
                "q1",
                quantile(values, .25),
                "median",
                quantile(values, .5),
                "q3",
                quantile(values, .75),
                "max",
                values.getLast(),
                "count",
                (double) values.size());
    }

    private static double quantile(List<Double> values, double p) {
        double location = p * (values.size() - 1);
        int left = (int) location;
        return values.get(left)
                + (values.get(Math.min(left + 1, values.size() - 1)) - values.get(left))
                        * (location - left);
    }

    public record Ranked(
            Employer employer,
            String tier,
            int rank,
            double score,
            double coverage,
            Map<String, Double> dimensions,
            Map<String, Double> effective,
            List<String> missing) {
        public Map<String, Object> json(boolean full) {
            Map<String, Object> data =
                    full ? point(employer) : object("id", employer.id, "name", employer.name);
            data.putAll(
                    object(
                            "tier",
                            tier,
                            "rank",
                            rank,
                            "score",
                            score,
                            "coverage",
                            coverage,
                            "dimensions",
                            dimensions,
                            "effectiveWeights",
                            effective,
                            "missing",
                            missing));
            return data;
        }
    }

    public record Rankings(long population, List<Ranked> ranked) {}

    public Rankings rank(
            Connection c,
            Market.View view,
            Market.Filter original,
            int threshold,
            List<Double> weights)
            throws SQLException {
        Market.Filter eligible =
                new Market.Filter(
                        original.date(),
                        original.start(),
                        original.exact(),
                        "a",
                        original.query(),
                        original.towns(),
                        original.counties(),
                        original.sics(),
                        original.multi(),
                        original.limit(),
                        original.page());
        var data = load(c, view, eligible, "GBP", "ANY");
        double totalWeight = weights.stream().mapToDouble(Double::doubleValue).sum();
        if (totalWeight <= 0 || weights.size() != DIMENSIONS.size()) {
            throw new IllegalArgumentException("At least one positive weight is required");
        }
        List<Ranked> scores = new ArrayList<>();
        var days =
                rows(
                        c,
                        "SELECT published_on FROM sponsor_snapshots WHERE valid=1 AND published_on<=? ORDER BY published_on",
                        view.day());
        var oldest = days.isEmpty() ? view.day() : str(days.getFirst(), "published_on");
        boolean hasSponsorshipHistory =
                days.size() > 1
                        && ChronoUnit.DAYS.between(
                                        LocalDate.parse(oldest), LocalDate.parse(view.sourceDay()))
                                >= 30;
        for (var e : data.employers) {
            Map<String, Double> measures = new LinkedHashMap<>();
            if (e.salary != null
                    && e.current.scope.equals(e.salary.scope)
                    && e.current.end.equals(e.salary.end)) {
                measures.put(
                        "salary",
                        bounded(50 + 45 * Math.tanh((e.salary.wage / threshold - 1) * 1.5)));
            }
            var growth =
                    GROWTH_KEYS.subList(0, 4).stream()
                            .map(e.growth::get)
                            .filter(Objects::nonNull)
                            .mapToDouble(x -> bounded(50 + 175 * x))
                            .average();
            if (growth.isPresent()) measures.put("growth", growth.getAsDouble());
            var stability = new ArrayList<Double>();
            if (e.current.value("net_assets") != null) {
                stability.add(e.current.value("net_assets") >= 0 ? 80. : 15.);
            }
            if (e.current.value("net_profit") != null) {
                stability.add(e.current.value("net_profit") >= 0 ? 75. : 30.);
            }
            if (e.growth.get("cash") != null) {
                stability.add(bounded(50 + 100 * e.growth.get("cash")));
            }
            if (e.growth.get("liabilities") != null) {
                stability.add(bounded(55 - 100 * e.growth.get("liabilities")));
            }
            if (!stability.isEmpty()) {
                measures.put(
                        "stability",
                        stability.stream()
                                .mapToDouble(Double::doubleValue)
                                .average()
                                .orElseThrow());
            }
            Double staff = e.current.value("employees");
            if (staff != null) {
                measures.put("size", bounded(100 * Math.log1p(staff) / Math.log(10_001)));
            }
            if (hasSponsorshipHistory) {
                measures.put(
                        "sponsorship",
                        bounded(
                                100.
                                        * ChronoUnit.DAYS.between(
                                                LocalDate.parse(e.since),
                                                LocalDate.parse(view.sourceDay()))
                                        / 365));
            }
            Map<String, Double> effective = new LinkedHashMap<>();
            List<String> missing =
                    DIMENSIONS.stream().filter(name -> !measures.containsKey(name)).toList();
            double coveredWeight = 0;
            for (int i = 0; i < DIMENSIONS.size(); i++) {
                if (measures.containsKey(DIMENSIONS.get(i))) coveredWeight += weights.get(i);
            }
            double coverageRatio = coveredWeight / totalWeight;
            long ratedDimensions = 0;
            for (int i = 0; i < DIMENSIONS.size(); i++) {
                if (weights.get(i) > 0 && measures.containsKey(DIMENSIONS.get(i))) {
                    ratedDimensions++;
                }
            }
            if (coverageRatio < .60
                    || ratedDimensions < 2
                    || (weights.getFirst() > 0 && !measures.containsKey("salary"))) {
                continue;
            }
            double score = 0;
            for (int i = 0; i < DIMENSIONS.size(); i++) {
                String k = DIMENSIONS.get(i);
                if (measures.containsKey(k) && weights.get(i) > 0) {
                    double impact = weights.get(i) / coveredWeight;
                    effective.put(k, impact);
                    score += impact * measures.get(k);
                }
            }
            scores.add(
                    new Ranked(
                            e,
                            coverageRatio >= .85 ? "High coverage" : "Limited coverage",
                            0,
                            score,
                            coverageRatio,
                            measures,
                            effective,
                            missing));
        }
        scores.sort(
                Comparator.comparing(Ranked::tier)
                        .thenComparing(Comparator.comparingDouble(Ranked::score).reversed())
                        .thenComparingLong(r -> r.employer.id));
        Map<String, Integer> tierRanks = new HashMap<>();
        return new Rankings(
                data.total,
                scores.stream()
                        .map(
                                row ->
                                        new Ranked(
                                                row.employer,
                                                row.tier,
                                                tierRanks.merge(row.tier, 1, Integer::sum),
                                                row.score,
                                                row.coverage,
                                                row.dimensions,
                                                row.effective,
                                                row.missing))
                        .toList());
    }

    public Map<String, Object> ranking(
            Connection c,
            Market.View view,
            Market.Filter filter,
            int threshold,
            List<Double> weights,
            String tier)
            throws SQLException {
        if (!view.available()) return Market.empty(view);
        var calculated = rank(c, view, filter, threshold, weights);
        var tierRows = calculated.ranked.stream().filter(r -> r.tier.equals(tier)).toList();
        var page =
                tierRows.stream()
                        .skip((long) (filter.page() - 1) * filter.limit())
                        .limit(filter.limit())
                        .map(r -> r.json(true))
                        .toList();
        List<Integer> bins = new ArrayList<>(Collections.nCopies(10, 0));
        for (var row : tierRows) {
            int idx = Math.min(9, (int) (row.score / 10));
            bins.set(idx, bins.get(idx) + 1);
        }
        var history =
                rows(
                        c,
                        """
                SELECT h.observed_on AS day,h.rank_position AS value,h.score,h.org_id AS id,o.name,h.tier FROM employer_score_history h
                JOIN organisations o ON o.id=h.org_id WHERE h.observed_on<=? AND h.observed_on>=? AND h.rank_position<=10 AND h.tier=?
                ORDER BY h.observed_on,h.rank_position LIMIT 3650
                """,
                        view.day(),
                        filter.start() == null
                                ? LocalDate.parse(view.day()).minusDays(365).toString()
                                : filter.start(),
                        tier);
        List<Map<String, Object>> movement = new ArrayList<>();
        if (threshold == Market.DEFAULT_THRESHOLD
                && weights.equals(DEFAULT_WEIGHTS)
                && !filter.filtered()) {
            var prior =
                    one(
                            c,
                            "SELECT MAX(observed_on) AS day FROM daily_market_metrics WHERE observed_on<?",
                            view.day());
            if (prior != null && prior.get("day") != null) {
                var priorRanks = new HashMap<Long, Long>();
                for (var r :
                        rows(
                                c,
                                "SELECT org_id,rank_position FROM employer_score_history WHERE observed_on=? AND tier=?",
                                prior.get("day"),
                                tier)) {
                    priorRanks.put(id(r, "org_id"), id(r, "rank_position"));
                }
                for (var row : tierRows.stream().limit(30).toList()) {
                    Long before = priorRanks.get(row.employer.id);
                    movement.add(
                            object(
                                    "id",
                                    row.employer.id,
                                    "name",
                                    row.employer.name,
                                    "rank",
                                    row.rank,
                                    "previous",
                                    before,
                                    "movement",
                                    before == null ? null : before - row.rank,
                                    "newPriority",
                                    row.rank <= 25 && (before == null || before > 25)));
                }
            }
        }
        return object(
                "available",
                true,
                "rows",
                page,
                "page",
                filter.page(),
                "limit",
                filter.limit(),
                "total",
                tierRows.size(),
                "population",
                calculated.population,
                "rated",
                calculated.ranked.size(),
                "unrated",
                calculated.population - calculated.ranked.size(),
                "tier",
                tier,
                "weights",
                weights,
                "threshold",
                threshold,
                "histogram",
                bins,
                "dimensions",
                DIMENSIONS,
                "model",
                VERSION,
                "points",
                Market.sample(tierRows, 2000).stream().map(r -> r.json(false)).toList(),
                "history",
                threshold == Market.DEFAULT_THRESHOLD
                                && weights.equals(DEFAULT_WEIGHTS)
                                && !filter.filtered()
                        ? history
                        : List.of(),
                "movement",
                movement);
    }

    private static double bounded(double value) {
        return Math.min(100, Math.max(0, value));
    }
}
