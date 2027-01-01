package uk.employment.radar.service;

import com.fasterxml.jackson.core.type.TypeReference;
import uk.employment.radar.model.Db;

import java.sql.*;
import java.time.LocalDate;
import java.util.*;

import static uk.employment.radar.model.Db.*;
import static uk.employment.radar.source.SponsorRegister.batch;

public final class DailyJobs {
    public static final String VERSION = "market-1";
    private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {};
    private final Db db;
    private final Market market;
    private final EmployerAnalysis analysis;

    public DailyJobs(Db db) {
        this.db = db;
        market = new Market(db);
        analysis = new EmployerAnalysis(db);
    }

    public SyncService.Result calculate(LocalDate day) throws SQLException {
        String observed = day.toString();
        Market.Filter filter = Market.Filter.defaults(observed);
        return db.transaction(
                c -> {
                    Market.View view = market.view(c, filter);
                    if (!view.available()) {
                        return new SyncService.Result(
                                "NO_DATA_CHANGE",
                                "Awaiting a validated sponsor baseline",
                                null,
                                null);
                    }
                    Market.rebuildIndex(c, view);
                    view = market.view(c, filter);
                    var overview = market.overview(c, view, filter);
                    var finance = analysis.load(c, view, filter, "ANY", "ANY");
                    var ranked =
                            analysis.rank(
                                    c,
                                    view,
                                    filter,
                                    Market.DEFAULT_THRESHOLD,
                                    EmployerAnalysis.DEFAULT_WEIGHTS);
                    assessRisk(c, view, finance);
                    saveScores(c, observed, ranked);
                    saveGroups(c, view, filter, finance);
                    recordQuality(c, observed, view, overview);
                    update(c, "DELETE FROM industry_locations WHERE observed_on=?", observed);
                    update(
                            c,
                            "INSERT INTO industry_locations VALUES (?,?)",
                            observed,
                            encode(market.cross(c, view, filter)));
                    update(c, "DELETE FROM system_settings WHERE setting_key='market.dirty'");
                    long high =
                            finance.employers().stream()
                                    .filter(
                                            e ->
                                                    e.salary() != null
                                                            && e.salary().wage()
                                                                    > Market.DEFAULT_THRESHOLD)
                                    .count();
                    long risks =
                            number(
                                    c,
                                    "SELECT COUNT(*) FROM risk_events WHERE opened_on<=? AND (closed_on IS NULL OR closed_on>?)",
                                    observed,
                                    observed);
                    update(c, "DELETE FROM wage_distributions WHERE observed_on=?", observed);
                    var wages =
                            finance.employers().stream()
                                    .filter(e -> e.salary() != null)
                                    .map(e -> e.salary().wage())
                                    .sorted()
                                    .toList();
                    update(
                            c,
                            "INSERT INTO wage_distributions VALUES (?,?)",
                            observed,
                            encode(wages));
                    var payload =
                            object(
                                    "overview",
                                    overview,
                                    "highAtDefaultThreshold",
                                    high,
                                    "rated",
                                    ranked.ranked().size(),
                                    "openRisks",
                                    risks);
                    update(c, "DELETE FROM daily_market_metrics WHERE observed_on=?", observed);
                    long file = id(view.snapshot(), "file_id");
                    update(
                            c,
                            "INSERT INTO daily_market_metrics VALUES (?,?,?,?,?)",
                            observed,
                            file,
                            now(),
                            VERSION,
                            encode(payload));
                    return new SyncService.Result(
                            "UPDATED",
                            "Calculated market aggregates, coverage, scores and risk signals",
                            file,
                            finance.total());
                });
    }

    private static void saveScores(Connection c, String observed, EmployerAnalysis.Rankings ranks)
            throws SQLException {
        update(c, "DELETE FROM employer_scores");
        update(
                c,
                "DELETE FROM employer_score_history WHERE observed_on=? AND model_version=?",
                observed,
                EmployerAnalysis.VERSION);
        try (var current =
                        c.prepareStatement("INSERT INTO employer_scores VALUES (?,?,?,?,?,?,?,?)");
                var history =
                        c.prepareStatement(
                                "INSERT INTO employer_score_history VALUES (?,?,?,?,?,?,?,?)")) {
            int pending = 0;
            for (var rank : ranks.ranked()) {
                Object[] data = {
                    rank.employer().id(),
                    observed,
                    EmployerAnalysis.VERSION,
                    rank.score(),
                    rank.coverage(),
                    rank.tier(),
                    rank.rank(),
                    encode(rank.json(false))
                };
                batch(current, data);
                batch(history, data);
                if (++pending % 500 == 0) {
                    current.executeBatch();
                    history.executeBatch();
                }
            }
            current.executeBatch();
            history.executeBatch();
        }
    }

    private record Risk(long org, String type, String evidence) {
        String key() {
            return org + "/" + type;
        }
    }

    private void assessRisk(Connection c, Market.View view, EmployerAnalysis.Data finance)
            throws SQLException {
        String day = view.day();
        Map<String, Risk> signals = new LinkedHashMap<>();
        var cohort = Market.scope(view, Market.Filter.defaults(day));
        String flags =
                " AND (o.accounts_due<? OR o.confirmation_due<? OR (o.company_status IS NOT NULL AND o.company_status<>'Active'))";
        try (var st =
                        prepare(
                                c,
                                "SELECT o.id,o.company_status,o.accounts_due,o.confirmation_due,o.file_id,o.profile_on "
                                        + cohort.sql()
                                        + flags,
                                cohort.params(day, day));
                var rs = st.executeQuery()) {
            while (rs.next()) {
                long id = rs.getLong(1);
                String status = rs.getString(2), accounts = rs.getString(3), conf = rs.getString(4);
                long file = rs.getLong(5);
                String release = rs.getString(6);
                if (status != null && !status.isBlank() && !status.equalsIgnoreCase("active")) {
                    signal(
                            signals,
                            id,
                            status.toLowerCase(Locale.ROOT).matches(".*(?:liquidat|insolvency).*")
                                    ? "LIQUIDATION_STATUS"
                                    : "REGISTRATION_STATUS",
                            object("status", status, "file", file, "release", release));
                }
                if (accounts != null && accounts.compareTo(day) < 0) {
                    signal(
                            signals,
                            id,
                            "ACCOUNTS_DUE_PASSED",
                            object("due", accounts, "file", file, "release", release));
                }
                if (conf != null && conf.compareTo(day) < 0) {
                    signal(
                            signals,
                            id,
                            "CONFIRMATION_DUE_PASSED",
                            object("due", conf, "file", file, "release", release));
                }
            }
        }
        for (var e : finance.employers()) {
            var latest = e.current();
            var prior = e.prior();
            if (negative(latest.metrics().get("net_assets"))) {
                signal(
                        signals,
                        e.id(),
                        "NEGATIVE_NET_ASSETS",
                        object(
                                "report",
                                latest.id(),
                                "value",
                                latest.metrics().get("net_assets"),
                                "currency",
                                latest.currency(),
                                "scope",
                                latest.scope()));
            }
            if (negative(e.growth().get("cash_delta"))) {
                signal(
                        signals,
                        e.id(),
                        "CASH_DECLINE",
                        object(
                                "report",
                                latest.id(),
                                "prior",
                                prior.id(),
                                "delta",
                                e.growth().get("cash_delta")));
            }
            if (e.growth().getOrDefault("liabilities_delta", 0.) > 0) {
                signal(
                        signals,
                        e.id(),
                        "LIABILITIES_INCREASE",
                        object(
                                "report",
                                latest.id(),
                                "prior",
                                prior.id(),
                                "delta",
                                e.growth().get("liabilities_delta")));
            }
            if (prior != null
                    && negative(latest.metrics().get("net_profit"))
                    && negative(prior.metrics().get("net_profit"))) {
                signal(
                        signals,
                        e.id(),
                        "CONSECUTIVE_LOSSES",
                        object("report", latest.id(), "prior", prior.id()));
            }
        }
        for (var row :
                rows(
                        c,
                        """
                SELECT e.org_id,e.event_type,e.event_on,e.file_id,s.end_on FROM sponsor_status_history e
                JOIN sponsor_snapshots snapshot ON snapshot.file_id=e.file_id AND snapshot.valid=1
                JOIN sponsor_roster s ON s.org_id=e.org_id AND (s.end_on=e.event_on OR s.start_on=e.event_on)
                WHERE e.event_on<=? AND e.event_type IN ('EXIT','A_TO_B','SKILLED_REMOVED') AND
                ((e.event_type='EXIT' AND s.end_on=e.event_on AND NOT EXISTS (
                   SELECT 1 FROM sponsor_roster future WHERE future.org_id=e.org_id AND future.start_on>=e.event_on AND future.start_on<=?))
                 OR (e.event_type<>'EXIT' AND s.start_on=e.event_on AND (s.end_on IS NULL OR s.end_on>?)))
                """,
                        day,
                        day,
                        day)) {
            signal(signals, id(row, "org_id"), "SPONSOR_" + str(row, "event_type"), row);
        }
        var open = new HashMap<String, Long>();
        for (var row :
                rows(c, "SELECT id,org_id,risk_type FROM risk_events WHERE closed_on IS NULL")) {
            open.put(id(row, "org_id") + "/" + str(row, "risk_type"), id(row, "id"));
        }
        try (var close = c.prepareStatement("UPDATE risk_events SET closed_on=? WHERE id=?");
                var save =
                        c.prepareStatement(
                                db.ignore()
                                        + " INTO risk_events(org_id,risk_type,opened_on,closed_on,evidence_json,version_key) VALUES (?,?,?,NULL,?,?)");
                var reopen =
                        c.prepareStatement(
                                "UPDATE risk_events SET closed_on=NULL,evidence_json=? WHERE org_id=? AND risk_type=? AND opened_on=?")) {
            int count = 0;
            for (var risk : signals.values()) {
                if (open.remove(risk.key()) == null) {
                    batch(save, risk.org, risk.type, day, risk.evidence, VERSION);
                    batch(reopen, risk.evidence, risk.org, risk.type, day);
                }
                if (++count % 1000 == 0) {
                    save.executeBatch();
                    reopen.executeBatch();
                }
            }
            save.executeBatch();
            reopen.executeBatch();
            count = 0;
            for (long id : open.values()) {
                batch(close, day, id);
                if (++count % 1000 == 0) close.executeBatch();
            }
            close.executeBatch();
        }
    }

    private static boolean negative(Double value) {
        return value != null && value < 0;
    }

    private static void signal(
            Map<String, Risk> all, long id, String type, Map<String, Object> evidence) {
        var risk = new Risk(id, type, encode(evidence));
        all.put(risk.key(), risk);
    }

    private static final class Segment {
        long financial;
        long salary;
        long high;
        final List<Double> references = new ArrayList<>();

        void add(EmployerAnalysis.Employer e) {
            if (e.current().metrics().keySet().stream()
                    .anyMatch(
                            k ->
                                    !Set.of(
                                                    "employees",
                                                    "wages",
                                                    "pension",
                                                    "social_security",
                                                    "staff_costs")
                                            .contains(k))) {
                financial++;
            }
            if (e.salary() != null) {
                salary++;
                references.add(e.salary().wage());
                if (e.salary().wage() > Market.DEFAULT_THRESHOLD) high++;
            }
        }

        Map<String, Object> json() {
            references.sort(Double::compare);
            int n = references.size();
            Double median =
                    n == 0 ? null : (references.get((n - 1) / 2) + references.get(n / 2)) / 2;
            return object(
                    "financial", financial, "salary", salary, "high", high, "median_wage", median);
        }
    }

    private void saveGroups(
            Connection c, Market.View view, Market.Filter filter, EmployerAnalysis.Data finance)
            throws SQLException {
        String day = view.day();
        var dayForEvents = view.sourceDay();
        boolean validChange =
                day.equals(dayForEvents) && id(view.snapshot(), "first_snapshot") == 0;
        update(c, "DELETE FROM industry_metrics WHERE observed_on=?", day);
        update(c, "DELETE FROM geographic_metrics WHERE observed_on=?", day);
        Map<String, Segment> industry = new HashMap<>(), geography = new HashMap<>();
        for (var e : finance.employers()) {
            industry.computeIfAbsent(
                            e.sic() == null || e.sic().isEmpty() ? "Unknown" : e.sic(),
                            ignored -> new Segment())
                    .add(e);
            geography
                    .computeIfAbsent(
                            "town/" + uk.employment.radar.model.Text.key(e.town()),
                            ignored -> new Segment())
                    .add(e);
            geography
                    .computeIfAbsent(
                            "county/" + uk.employment.radar.model.Text.key(e.county()),
                            ignored -> new Segment())
                    .add(e);
        }
        Map<String, Map<String, Object>> movements = new HashMap<>();
        if (validChange) {
            for (var event :
                    rows(
                            c,
                            """
                    SELECT COALESCE(NULLIF(p.sic,''),'Unknown') AS code,
                     COUNT(CASE WHEN h.event_type IN ('ENTRY','REENTRY') THEN 1 END) AS additions,
                     COUNT(CASE WHEN h.event_type='EXIT' THEN 1 END) AS exits
                    FROM sponsor_status_history h
                    LEFT JOIN company_identity_matches i ON i.org_id=h.org_id AND i.start_on<=? AND (i.end_on IS NULL OR i.end_on>?)
                    LEFT JOIN company_profile_history p ON p.company_number=i.company_number AND p.start_on<=? AND (p.end_on IS NULL OR p.end_on>?)
                    WHERE h.file_id=? GROUP BY COALESCE(NULLIF(p.sic,''),'Unknown')
                    """,
                            day,
                            day,
                            day,
                            day,
                            id(view.snapshot(), "file_id"))) {
                movements.put(str(event, "code"), event);
            }
        }
        try (var st = c.prepareStatement("INSERT INTO industry_metrics VALUES (?,?,?,?,?,?,?,?)")) {
            for (var group : market.industry(c, view, filter, 1500)) {
                String key = str(group, "code");
                var movement = movements.get(key);
                var out = industry.getOrDefault(key, new Segment()).json();
                batch(
                        st,
                        day,
                        key,
                        str(group, "label"),
                        id(group, "population"),
                        validChange ? (movement == null ? 0 : id(movement, "additions")) : null,
                        validChange ? (movement == null ? 0 : id(movement, "exits")) : null,
                        id(group, "matched"),
                        encode(out));
            }
            st.executeBatch();
        }
        try (var st =
                c.prepareStatement("INSERT INTO geographic_metrics VALUES (?,?,?,?,?,?,?,?)")) {
            for (String dimension : List.of("town", "county")) {
                for (var group : market.geo(c, view, filter, dimension, 20_000)) {
                    String key = str(group, "place");
                    var out =
                            geography
                                    .getOrDefault(
                                            dimension + "/" + (key.equals("unknown") ? "" : key),
                                            new Segment())
                                    .json();
                    out.put("legal_entities", group.get("legal_entities"));
                    out.put("matched", group.get("matched"));
                    batch(
                            st,
                            day,
                            dimension,
                            key,
                            str(group, "label"),
                            id(group, "population"),
                            validChange
                                    ? Objects.requireNonNullElse(group.get("additions"), 0)
                                    : null,
                            validChange ? Objects.requireNonNullElse(group.get("exits"), 0) : null,
                            encode(out));
                }
                st.executeBatch();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void recordQuality(
            Connection c, String day, Market.View view, Map<String, Object> overview)
            throws SQLException {
        Map<String, Object> counts = (Map<String, Object>) overview.get("matching");
        Map<String, Object> coverage = (Map<String, Object>) overview.get("coverage");
        Map<String, Object> missing = decode(str(view.snapshot(), "missing_fields"), JSON_OBJECT);
        var values = new LinkedHashMap<String, Double>();
        long all = id(counts, "cohort"), rows = id(view.snapshot(), "rows_count");
        values.put("sponsor.town", 1 - id(missing, "town") / (double) rows);
        values.put("sponsor.county", 1 - id(missing, "county") / (double) rows);
        if (all > 0) {
            values.put("identity.matched", id(counts, "matched") / (double) all);
            for (String key : List.of("financial", "employees", "wages")) {
                values.put("accounts." + key, id(coverage, key) / (double) all);
            }
        }
        values.put(
                "history.snapshots",
                (double) number(c, "SELECT COUNT(*) FROM sponsor_snapshots WHERE valid=1"));
        update(c, "DELETE FROM data_quality_metrics WHERE measured_on=?", day);
        try (var put = c.prepareStatement("INSERT INTO data_quality_metrics VALUES (?,?,?,?,?)")) {
            for (var entry : values.entrySet()) {
                batch(put, day, entry.getKey(), now(), entry.getValue(), VERSION);
            }
            put.executeBatch();
        }
    }

    public SyncService.Result publish(LocalDate today) throws SQLException {
        String day = today.toString();
        Market.Filter filter = Market.Filter.defaults(day);
        return db.transaction(
                c -> {
                    var view = market.view(c, filter);
                    Map<String, Object> overview = market.summary(c, view, filter);
                    var marketRow =
                            one(c, "SELECT * FROM daily_market_metrics WHERE observed_on=?", day);
                    var earlier =
                            one(
                                    c,
                                    "SELECT * FROM daily_market_metrics WHERE observed_on<? ORDER BY observed_on DESC LIMIT 1",
                                    day);
                    Map<String, Object> computed =
                            marketRow == null
                                    ? null
                                    : decode(str(marketRow, "payload"), JSON_OBJECT);
                    Map<String, Object> prior =
                            earlier == null ? null : decode(str(earlier, "payload"), JSON_OBJECT);
                    boolean sponsorRelease = view.available() && view.sourceDay().equals(day);
                    Long file = view.available() ? id(view.snapshot(), "file_id") : null;
                    var changes =
                            sponsorRelease
                                    ? rows(
                                            c,
                                            """
                    SELECT e.event_type,COUNT(*) AS value FROM sponsor_status_history e WHERE e.file_id=?
                    GROUP BY e.event_type ORDER BY value DESC,e.event_type
                    """,
                                            file)
                                    : List.of();
                    var industries =
                            rows(
                                    c,
                                    """
                    SELECT sic AS code,title AS label,population,additions,exits FROM industry_metrics
                    WHERE observed_on=? AND additions+exits>0 ORDER BY (additions-exits) DESC,code LIMIT 10
                    """,
                                    day);
                    var places =
                            rows(
                                    c,
                                    """
                    SELECT place_key AS code,label,population,additions,exits FROM geographic_metrics
                    WHERE observed_on=? AND dimension_key='county' AND additions+exits>0 ORDER BY (additions-exits) DESC,code LIMIT 10
                    """,
                                    day);
                    var filings =
                            rows(
                                    c,
                                    """
                    SELECT o.id,o.name,f.company_number,MAX(f.period_end) AS period_end,MAX(f.available_on) AS available_on
                    FROM financial_reports f JOIN source_files s ON s.id=f.file_id AND s.status='PROCESSED'
                    JOIN company_identity_matches i ON i.company_number=f.company_number AND i.start_on<=? AND (i.end_on IS NULL OR i.end_on>?)
                    JOIN organisations o ON o.id=i.org_id
                    WHERE f.available_on=? AND f.reporting_role='PRIMARY' GROUP BY o.id,o.name,f.company_number ORDER BY o.name LIMIT 20
                    """,
                                    day,
                                    day,
                                    day);
                    var wages =
                            rows(
                                    c,
                                    """
                    SELECT o.id,o.name,f.period_end,f.period_start,s.average_wage,f.scope,
                         (SELECT MAX(p.period_end) FROM financial_reports p JOIN salary_metrics w ON w.report_id=p.id
                         WHERE p.company_number=f.company_number AND p.document_sha=f.document_sha AND p.scope=f.scope
                           AND p.currency=f.currency AND p.period_end<f.period_start AND p.available_on<=f.available_on) AS prior_end,
                         (SELECT w.average_wage FROM financial_reports p JOIN salary_metrics w ON w.report_id=p.id
                         WHERE p.company_number=f.company_number AND p.document_sha=f.document_sha AND p.scope=f.scope
                           AND p.currency=f.currency AND p.period_end<f.period_start AND p.available_on<=f.available_on
                         ORDER BY p.period_end DESC,p.id DESC LIMIT 1) AS prior_wage
                    FROM financial_reports f JOIN salary_metrics s ON s.report_id=f.id
                    JOIN source_files sf ON sf.id=f.file_id AND sf.status='PROCESSED'
                    JOIN company_identity_matches i ON i.company_number=f.company_number AND i.start_on<=? AND (i.end_on IS NULL OR i.end_on>?)
                    JOIN organisations o ON o.id=i.org_id WHERE f.available_on=? AND f.reporting_role='PRIMARY'
                    ORDER BY s.average_wage DESC,o.id LIMIT 15
                    """,
                                    day,
                                    day,
                                    day);
                    for (var wage : wages) {
                        if (wage.get("prior_end") == null || wage.get("prior_wage") == null) {
                            continue;
                        }
                        long gap =
                                java.time.temporal.ChronoUnit.DAYS.between(
                                        LocalDate.parse(str(wage, "prior_end")),
                                        LocalDate.parse(str(wage, "period_start")));
                        if (gap >= 1 && gap <= 35) {
                            wage.put(
                                    "wage_change",
                                    decimal(wage, "average_wage") - decimal(wage, "prior_wage"));
                        }
                    }
                    var risk =
                            rows(
                                    c,
                                    """
                    SELECT r.risk_type,COUNT(*) AS value FROM risk_events r WHERE r.opened_on=? GROUP BY r.risk_type ORDER BY value DESC,r.risk_type
                    """,
                                    day);
                    var picks =
                            rows(
                                    c,
                                    """
                    SELECT h.org_id AS id,o.name,h.tier,h.score,h.coverage,h.rank_position AS rank_value,p.rank_position AS prior_rank
                    FROM employer_score_history h JOIN organisations o ON o.id=h.org_id
                    LEFT JOIN employer_score_history p ON p.org_id=h.org_id AND p.observed_on=? AND p.tier=h.tier AND p.model_version=h.model_version
                    WHERE h.observed_on=? AND h.rank_position<=8 ORDER BY h.tier,h.rank_position
                    """,
                                    earlier == null ? null : earlier.get("observed_on"),
                                    day);
                    var sync =
                            rows(
                                    c,
                                    """
                    SELECT r.source_id,r.status,r.started_at,r.finished_at,r.detail FROM data_sync_runs r
                    WHERE r.id IN (SELECT MAX(id) FROM data_sync_runs WHERE source_id IN ('sponsor','basic','accounts','monthly','accounts_parse','match') GROUP BY source_id)
                    ORDER BY r.source_id
                    """);
                    var payload =
                            object(
                                    "day",
                                    day,
                                    "sponsorRelease",
                                    sponsorRelease,
                                    "overview",
                                    overview,
                                    "changes",
                                    changes,
                                    "industry",
                                    industries,
                                    "geography",
                                    places,
                                    "accounts",
                                    filings,
                                    "salary",
                                    wages,
                                    "newRisks",
                                    risk,
                                    "priorities",
                                    picks,
                                    "sources",
                                    sync,
                                    "highAtDefaultThreshold",
                                    computed == null
                                            ? null
                                            : computed.get("highAtDefaultThreshold"),
                                    "previousHighAtDefaultThreshold",
                                    prior == null ? null : prior.get("highAtDefaultThreshold"),
                                    "previousReportDay",
                                    earlier == null ? null : earlier.get("observed_on"),
                                    "calculationStatus",
                                    computed == null ? "NO_DATA" : "AVAILABLE",
                                    "links",
                                    object(
                                            "market",
                                            "overview",
                                            "changes",
                                            "sponsorship",
                                            "industry",
                                            "industry",
                                            "geography",
                                            "geographic",
                                            "accounts",
                                            "financial",
                                            "salary",
                                            "salary",
                                            "risks",
                                            "risks",
                                            "priorities",
                                            "ranking",
                                            "sources",
                                            "quality"));
                    payload.put("demands", DemandCollector.snapshot(c, day));
                    payload.put("storage", StorageMonitor.summary(c, day));
                    int revision =
                            1
                                    + (int)
                                            number(
                                                    c,
                                                    "SELECT COALESCE(MAX(revision),0) FROM daily_intelligence_reports WHERE observed_on=?",
                                                    day);
                    update(
                            c,
                            "INSERT INTO daily_intelligence_reports VALUES (?,?,?,?,?)",
                            day,
                            revision,
                            now(),
                            file,
                            encode(payload));
                    return new SyncService.Result(
                            "UPDATED",
                            "Published deterministic daily intelligence, revision " + revision,
                            file,
                            null);
                });
    }
}
