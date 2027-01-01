package uk.employment.radar.source;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

import java.io.*;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;

import static uk.employment.radar.model.Db.object;

public final class AccountsParser {
    public static final String VERSION = "ixbrl-2";
    public static final List<String> METRICS =
            List.of(
                    "revenue",
                    "gross_profit",
                    "operating_profit",
                    "pre_tax_profit",
                    "net_profit",
                    "assets",
                    "fixed_assets",
                    "current_assets",
                    "cash",
                    "liabilities",
                    "current_liabilities",
                    "noncurrent_liabilities",
                    "net_assets",
                    "equity",
                    "employees",
                    "wages",
                    "pension",
                    "social_security",
                    "staff_costs");

    private record Tag(String metric, int priority, boolean instant) {}

    private static final Map<String, Tag> TAGS = tags();
    private static final Pattern NUMBER =
            Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[Ee][+-]?[0-9]{1,3})?");
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");

    private AccountsParser() {}

    private static Map<String, Tag> tags() {
        Map<String, Tag> out = new HashMap<>();
        tag(out, "revenue", false, "TurnoverRevenue", "Revenue", "Turnover", "SalesRevenueNet");
        tag(out, "gross_profit", false, "GrossProfitLoss", "GrossProfit");
        tag(
                out,
                "operating_profit",
                false,
                "OperatingProfitLoss",
                "ProfitLossFromOperatingActivities",
                "OperatingProfit");
        tag(
                out,
                "pre_tax_profit",
                false,
                "ProfitLossBeforeTax",
                "ProfitLossOnOrdinaryActivitiesBeforeTax");
        tag(
                out,
                "net_profit",
                false,
                "ProfitLoss",
                "ProfitLossOnOrdinaryActivitiesAfterTax",
                "ProfitLossForPeriod");
        tag(out, "assets", true, "Assets", "TotalAssets");
        tag(out, "fixed_assets", true, "FixedAssets", "NoncurrentAssets", "NonCurrentAssets");
        tag(out, "current_assets", true, "CurrentAssets");
        tag(out, "cash", true, "CashCashEquivalents", "CashAndCashEquivalents", "CashBankOnHand");
        tag(out, "liabilities", true, "Liabilities", "TotalLiabilities");
        tag(
                out,
                "current_liabilities",
                true,
                "CurrentLiabilities",
                "CreditorsAmountsFallingDueWithinOneYear",
                "CreditorsAmountsFallingDueWithinOneYearBalanceSheetSubtotal");
        tag(
                out,
                "noncurrent_liabilities",
                true,
                "NoncurrentLiabilities",
                "CreditorsAmountsFallingDueAfterMoreThanOneYear",
                "CreditorsAmountsFallingDueAfterMoreThanOneYearBalanceSheetSubtotal");
        tag(
                out,
                "net_assets",
                true,
                "NetAssetsLiabilities",
                "NetAssets",
                "NetAssetsLiabilitiesIncludingPensionAssetLiability");
        tag(
                out,
                "equity",
                true,
                "Equity",
                "ShareholderFunds",
                "ShareholdersFunds",
                "StockholdersEquity");
        tag(
                out,
                "employees",
                false,
                "AverageNumberEmployeesDuringPeriod",
                "AverageNumberOfEmployeesDuringPeriod",
                "AverageNumberOfEmployees");
        tag(out, "wages", false, "WagesSalaries", "WagesAndSalaries");
        tag(
                out,
                "pension",
                false,
                "PensionOtherPost-employmentBenefitCostsOtherPensionCosts",
                "OtherPensionCosts",
                "PensionCosts");
        tag(
                out,
                "social_security",
                false,
                "SocialSecurityCosts",
                "SocialSecurityExpense",
                "EmployerSocialSecurityCosts");
        tag(
                out,
                "staff_costs",
                false,
                "StaffCostsEmployeeBenefitsExpense",
                "EmployeeBenefitsExpense",
                "StaffCosts",
                "TotalStaffCosts");
        return Map.copyOf(out);
    }

    private static void tag(
            Map<String, Tag> tags, String metric, boolean instant, String... names) {
        for (int i = 0; i < names.length; i++) {
            tags.put(names[i].toLowerCase(Locale.ROOT), new Tag(metric, i, instant));
        }
    }

    private record Context(
            String id,
            String entity,
            String start,
            String end,
            String scope,
            boolean segment,
            boolean instant) {
        String comparable() {
            return entity + "|" + start + "|" + end + "|" + scope;
        }
    }

    private record Period(String start, String end, String scope, String currency) {}

    private record Fact(
            Double number, String tag, Context context, int priority, boolean conflict) {}

    public record Report(
            String start,
            String end,
            String scope,
            String currency,
            String filedOn,
            boolean comparative,
            Map<String, Double> metrics,
            Map<String, Object> provenance,
            Double wageReference) {}

    public static List<Report> parse(
            byte[] bytes, String filename, String companyNumber, String balanceDay)
            throws IOException {
        if (bytes.length == 0) return List.of();
        Document document;
        try (var stream = new ByteArrayInputStream(bytes)) {
            document = Jsoup.parse(stream, null, "", Parser.xmlParser());
        }
        if (document.getElementsByTag("xbrli:context").isEmpty()
                && filename.toLowerCase(Locale.ROOT).matches(".*\\.x?html?$")) {
            try (var stream = new ByteArrayInputStream(bytes)) {
                Document alternative = Jsoup.parse(stream, null, "", Parser.htmlParser());
                if (document.getAllElements().size() < alternative.getAllElements().size()) {
                    document = alternative;
                }
            }
        }
        return facts(document, companyNumber, balanceDay);
    }

    private static List<Report> facts(Document document, String companyNumber, String balanceDay) {
        Map<String, String> units = new HashMap<>();
        Map<String, Context> contexts = new HashMap<>();
        List<Element> measures = new ArrayList<>();
        List<Element> periods = new ArrayList<>();
        Set<String> scopeEvidence = new HashSet<>();
        String filedOn = null;
        boolean explicitClassification = false;
        for (Element element : document.getAllElements()) {
            String local = local(element.normalName());
            switch (local) {
                case "unit" -> {
                    String measure = child(element, "measure");
                    if (measure != null && !measure.isBlank() && element.childrenSize() == 1) {
                        String token = measure.toLowerCase(Locale.ROOT);
                        String value = local(measure).toUpperCase(Locale.ROOT);
                        if (token.endsWith(":pure")
                                || token.endsWith(":employees")
                                || token.equals("pure")) {
                            units.put(element.id(), "COUNT");
                        } else if (CURRENCY.matcher(value).matches()) {
                            units.put(element.id(), value);
                        }
                    }
                }
                case "context" -> {
                    var context = context(element, companyNumber);
                    if (context == null) continue;
                    contexts.put(context.id, context);
                    if (!context.scope.equals("UNCLASSIFIED")) scopeEvidence.add(context.scope);
                }
                default -> {
                    if (!element.hasAttr("contextRef")) continue;
                    String token = tagName(element);
                    if (TAGS.containsKey(token)) measures.add(element);
                    if (token.matches(
                            ".*(?:accounts|report).*(consolidated|consolidation).*truefalse")) {
                        String value = element.text().strip().toLowerCase(Locale.ROOT);
                        if (value.equals("true") || value.equals("yes")) {
                            scopeEvidence.add("GROUP");
                            explicitClassification = true;
                        }
                        if (value.equals("false") || value.equals("no")) {
                            scopeEvidence.add("ENTITY");
                            explicitClassification = true;
                        }
                    }
                    if (token.equals("typeofaccounts")
                            || token.equals("accountstype")
                            || token.equals("entitycompanygroup")) {
                        String value = element.text().strip().toLowerCase(Locale.ROOT);
                        if (value.equals("group") || value.equals("consolidated")) {
                            scopeEvidence.add("GROUP");
                            explicitClassification = true;
                        }
                        if (value.equals("company") || value.equals("individual")) {
                            scopeEvidence.add("ENTITY");
                            explicitClassification = true;
                        }
                        if (token.equals("accountstype") && value.contains("group ")) {
                            scopeEvidence.add("GROUP");
                            explicitClassification = true;
                        }
                    }
                    if (Set.of("dateaccountsfiled", "dateaccountsregistered", "filingdate")
                            .contains(token)) {
                        String day = validDay(element.text());
                        if (day != null) filedOn = day;
                    }
                    if (token.equals("startdateforperiodcoveredbyreport")) periods.add(element);
                }
            }
        }
        // Scope is inherited by unsegmented facts only when an explicit report-level statement
        // supports it.
        String inherited =
                explicitClassification && scopeEvidence.size() == 1
                        ? scopeEvidence.iterator().next()
                        : "UNCLASSIFIED";
        Map<String, Set<String>> startDates = new HashMap<>();
        Map<String, Set<String>> currencies = new HashMap<>();
        Map<Period, Map<String, Fact>> result = new LinkedHashMap<>();
        List<Element> counts = new ArrayList<>();
        for (Element item : measures) {
            Tag tag = TAGS.get(tagName(item));
            Context ctx = canonical(contexts.get(item.attr("contextRef")), inherited);
            String unit = units.get(item.attr("unitRef"));
            if (ctx == null || ctx.segment || unit == null || ctx.instant != tag.instant) continue;
            if (tag.metric.equals("employees")) {
                if (unit.equals("COUNT")) counts.add(item);
                continue;
            }
            if (unit.equals("COUNT") || ctx.instant) continue;
            var value = numeric(item);
            if (value == null) continue;
            startDates
                    .computeIfAbsent(ctx.scope + "|" + ctx.end, ignored -> new TreeSet<>())
                    .add(ctx.start);
            currencies
                    .computeIfAbsent(ctx.scope + "|" + ctx.end, ignored -> new TreeSet<>())
                    .add(unit);
            var key = new Period(ctx.start, ctx.end, ctx.scope, unit);
            put(result, key, tag, value, item, ctx);
        }
        for (var item : periods) {
            Context ctx = canonical(contexts.get(item.attr("contextRef")), inherited);
            String start = validDay(item.text());
            if (ctx != null && !ctx.segment && start != null && ctx.end.equals(balanceDay)) {
                startDates
                        .computeIfAbsent(ctx.scope + "|" + ctx.end, ignored -> new TreeSet<>())
                        .add(start);
            }
        }
        for (var item : counts) {
            Context ctx = canonical(contexts.get(item.attr("contextRef")), inherited);
            var value = numeric(item);
            // Some filings apply a percentage or currency scale to a pure headcount.
            // Keep the source instance, but exclude the ambiguous denominator.
            String scale = item.attr("scale");
            if (value == null || value < 0 || (!scale.isBlank() && !scale.equals("0"))) continue;
            startDates
                    .computeIfAbsent(ctx.scope + "|" + ctx.end, ignored -> new TreeSet<>())
                    .add(ctx.start);
            String grouping = ctx.scope + "|" + ctx.end;
            Set<String> relevant = currencies.get(grouping);
            if (relevant == null) {
                relevant = new TreeSet<>();
                for (var candidate : measures) {
                    var candidateCtx =
                            canonical(contexts.get(candidate.attr("contextRef")), inherited);
                    String unit = units.get(candidate.attr("unitRef"));
                    if (candidateCtx != null
                            && !candidateCtx.segment
                            && candidateCtx.scope.equals(ctx.scope)
                            && candidateCtx.end.equals(ctx.end)
                            && unit != null
                            && !unit.equals("COUNT")) {
                        relevant.add(unit);
                    }
                }
                if (relevant.isEmpty()) relevant.add("XXX");
                currencies.put(grouping, relevant);
            }
            for (String unit : relevant) {
                put(
                        result,
                        new Period(ctx.start, ctx.end, ctx.scope, unit),
                        TAGS.get(tagName(item)),
                        value,
                        item,
                        ctx);
            }
        }
        for (Element item : measures) {
            Tag tag = TAGS.get(tagName(item));
            if (!tag.instant) continue;
            Context ctx = canonical(contexts.get(item.attr("contextRef")), inherited);
            String unit = units.get(item.attr("unitRef"));
            if (ctx == null || ctx.segment || !ctx.instant || unit == null || unit.equals("COUNT")) {
                continue;
            }
            Double value = numeric(item);
            if (value == null) continue;
            Set<String> starts = startDates.get(ctx.scope + "|" + ctx.end);
            String start = starts != null && starts.size() == 1 ? starts.iterator().next() : null;
            put(result, new Period(start, ctx.end, ctx.scope, unit), tag, value, item, ctx);
        }
        List<Report> reports = new ArrayList<>();
        for (var entry : result.entrySet()) {
            var key = entry.getKey();
            if (key.end.compareTo(balanceDay) > 0
                    || LocalDate.parse(key.end).isBefore(LocalDate.parse(balanceDay).minusYears(2))) {
                continue;
            }
            Map<String, Double> values = new LinkedHashMap<>();
            Map<String, Object> provenance = new LinkedHashMap<>();
            var evidence = entry.getValue();
            evidence.forEach(
                    (metric, value) -> {
                        if (!value.conflict) {
                            values.put(metric, value.number);
                            provenance.put(
                                    metric, object("tag", value.tag, "context", value.context.id));
                        } else {
                            provenance.put(
                                    metric,
                                    object(
                                            "tag",
                                            value.tag,
                                            "context",
                                            value.context.id,
                                            "conflictingDuplicates",
                                            true));
                        }
                    });
            if (values.isEmpty()) continue;
            Double reference = null;
            Fact wages = evidence.get("wages"), employees = evidence.get("employees");
            if (key.currency.equals("GBP")
                    && annual(key.start, key.end)
                    && wages != null
                    && employees != null
                    && !wages.conflict
                    && !employees.conflict
                    && wages.number >= 0
                    && employees.number > 0
                    && wages.context.comparable().equals(employees.context.comparable())) {
                reference = wages.number / employees.number;
            }
            reports.add(
                    new Report(
                            key.start,
                            key.end,
                            key.scope,
                            key.currency,
                            filedOn,
                            !key.end.equals(balanceDay),
                            values,
                            provenance,
                            reference));
        }
        return List.copyOf(reports);
    }

    private static String tagName(Element item) {
        return local(item.hasAttr("name") ? item.attr("name") : item.normalName())
                .toLowerCase(Locale.ROOT);
    }

    private static Context context(Element item, String number) {
        String id = item.id(),
                entity = child(item, "identifier"),
                start = validDay(child(item, "startdate"));
        String end = validDay(child(item, "enddate"));
        boolean instant = end == null;
        if (instant) end = validDay(child(item, "instant"));
        if (id.isBlank()
                || end == null
                || (!instant && (start == null || start.compareTo(end) > 0))) {
            return null;
        }
        if (entity == null || entity.isBlank()) return null;
        String code = entity.strip().toUpperCase(Locale.ROOT);
        if (code.matches("[A-Z0-9]{8}") && !code.equals(number)) return null;
        if (code.matches("[0-9]{1,7}") && !("0".repeat(8 - code.length()) + code).equals(number)) {
            return null;
        }
        String scope = "UNCLASSIFIED";
        boolean segment = false;
        for (Element child : item.getAllElements()) {
            String kind = local(child.normalName());
            if (kind.equals("typedmember")) segment = true;
            if (!kind.equals("explicitmember")) continue;
            String dimension = local(child.attr("dimension")).toLowerCase(Locale.ROOT);
            String member = local(child.text()).toLowerCase(Locale.ROOT);
            if (dimension.contains("groupcompany")
                    || dimension.contains("companygroup")
                    || dimension.contains("consolidation")) {
                if (member.matches("group(member)?|consolidated(member)?|groupaccounts")) {
                    scope = "GROUP";
                } else if (member.matches(
                        "company(member)?|entity(member)?|parentcompany(member)?|separate(member)?|individual(member)?")) {
                    scope = "ENTITY";
                } else {
                    segment = true;
                }
            } else {
                segment = true;
            }
        }
        return new Context(id, code, start, end, scope, segment, instant);
    }

    private static Context canonical(Context context, String inherited) {
        if (context == null
                || !context.scope.equals("UNCLASSIFIED")
                || inherited.equals("UNCLASSIFIED")) {
            return context;
        }
        return new Context(
                context.id,
                context.entity,
                context.start,
                context.end,
                inherited,
                context.segment,
                context.instant);
    }

    private static String local(String name) {
        return name.substring(name.lastIndexOf(':') + 1);
    }

    private static String child(Element item, String tag) {
        for (Element child : item.getAllElements()) {
            if (local(child.normalName()).equalsIgnoreCase(tag)) return child.text();
        }
        return null;
    }

    private static void put(
            Map<Period, Map<String, Fact>> all,
            Period key,
            Tag tag,
            Double value,
            Element item,
            Context context) {
        var facts = all.computeIfAbsent(key, ignored -> new LinkedHashMap<>());
        var prior = facts.get(tag.metric);
        String label = item.hasAttr("name") ? item.attr("name") : item.tagName();
        if (prior == null || prior.priority > tag.priority) {
            facts.put(tag.metric, new Fact(value, label, context, tag.priority, false));
        } else if (prior.priority == tag.priority && Double.compare(prior.number, value) != 0) {
            facts.put(
                    tag.metric,
                    new Fact(prior.number, prior.tag, prior.context, prior.priority, true));
        }
    }

    private static String validDay(String value) {
        if (value == null) return null;
        String candidate = value.strip();
        if (candidate.length() >= 10) {
            try {
                return LocalDate.parse(candidate.substring(0, 10)).toString();
            } catch (DateTimeException ignored) {
            }
        }
        return null;
    }

    public static boolean annual(String start, String end) {
        if (start == null || end == null) return false;
        long days = ChronoUnit.DAYS.between(LocalDate.parse(start), LocalDate.parse(end)) + 1;
        return days >= 350 && days <= 380;
    }

    private static Double numeric(Element element) {
        if ("true".equalsIgnoreCase(element.attr("xsi:nil"))) return null;
        String format = local(element.attr("format")).toLowerCase(Locale.ROOT).replace("-", "");
        String original = element.text().strip().replace('−', '-').replace('–', '-');
        if (format.equals("zerodash") || format.equals("fixedzero")) {
            return original.matches("[-—0]") ? 0.0 : null;
        }
        if (!format.isEmpty()
                && !Set.of(
                                "numdotdecimal",
                                "numdotdecimalin",
                                "numcommadecimal",
                                "numspacecomma",
                                "numspacedot",
                                "numdotcomma",
                                "numcommadot",
                                "numunitdecimal",
                                "numunitdecimalin")
                        .contains(format)) {
            return null;
        }
        if (format.contains("unitdecimal") && !original.matches("[0-9\u00a0 ]+(?:\\.[0-9]+)?")) {
            return null;
        }
        String raw = original.replaceAll("[\\s\\u00a0\\u202f]", "");
        boolean bracket = raw.startsWith("(") && raw.endsWith(")");
        if (bracket) raw = raw.substring(1, raw.length() - 1);
        if (format.equals("numcommadecimal")
                || format.equals("numspacecomma")
                || format.equals("numdotcomma")) {
            raw = raw.replace(".", "").replace(',', '.');
        } else if (raw.contains(",")) {
            if (!raw.matches("[+-]?\\d{1,3}(,\\d{3})+(\\.\\d+)?")) return null;
            raw = raw.replace(",", "");
        }
        if (!NUMBER.matcher(raw).matches()) return null;
        try {
            String attr = element.attr("scale");
            int scale = attr.isBlank() ? 0 : Integer.parseInt(attr);
            if (Math.abs(scale) > 18) return null;
            double value = new BigDecimal(raw).scaleByPowerOfTen(scale).doubleValue();
            if (bracket || element.attr("sign").equals("-")) value = -Math.abs(value);
            if (Double.isFinite(value) && Math.abs(value) <= 1e18) {
                return value;
            }
            return null;
        } catch (NumberFormatException | ArithmeticException ignored) {
            return null;
        }
    }
}
