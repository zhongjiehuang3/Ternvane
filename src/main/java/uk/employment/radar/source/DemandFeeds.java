package uk.employment.radar.source;

import com.fasterxml.jackson.databind.JsonNode;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import uk.employment.radar.model.Text;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;

import static uk.employment.radar.model.Db.*;

/** Read-only public feeds. No arbitrary input URLs, attachments, contacts or raw page archive. */
public final class DemandFeeds {
    private DemandFeeds() {}

    static final class NoUKJobs extends IOException {
        NoUKJobs() {
            super("No UK rows. Previous vacancies preserved for review.");
        }
    }

    private static final String BASE = "https://www.find-tender.service.gov.uk/";
    private static final String RELEASES = BASE + "api/1.0/ocdsReleasePackages";
    public static final List<Official.Product> SOURCES =
            List.of(
                    new Official.Product(
                            "fts",
                            "Find a Tender · UK notices",
                            BASE,
                            "Open Government Licence v3.0 · third-party rights excluded",
                            "https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/",
                            "Daily notice changes. Only open tenders with a deadline qualify."),
                    new Official.Product(
                            "discovery",
                            "Employer careers · discovery",
                            "https://github.com/SimplifyJobs/New-Grad-Positions",
                            "Directory links only · SimplifyJobs and YC OSS",
                            "https://github.com/yc-oss/api",
                            "Match public careers links to unique companies in the UK register."));

    public record Entry(
            String reference,
            String name,
            String number,
            String title,
            String link,
            String published,
            String deadline,
            String reason,
            Map<String, Object> details) {}

    private static final Pattern UK =
            Pattern.compile(
                    "(?i)\\b(United Kingdom|UK|London|Bristol|Manchester|Cardiff|Edinburgh"
                            + "|Birmingham|Glasgow|Leeds|England|Scotland|Wales|Northern Ireland)\\b");
    private static final Pattern CONTACT =
            Pattern.compile(
                    "(?i)\\b(?:https?://|www\\.)\\S+|[\\w.+-]+@[\\w.-]+|(?:\\+44|\\b0\\d{2,4})["
                            + " ()\\d-]{7,16}\\d");
    private static final Pattern ACTION =
            Pattern.compile(
                    "(?i)\\b(drive|shape|establish|prospect|partner|conduct|owning"
                            + "|developing|delivering|expand|execute|demonstrate|coordinate"
                            + "|implementing|work|working|responsibilities|direct|sell|achieve"
                            + "|contribute|engage|manage|deliver|design|integrate|maintain|supply"
                            + "|replace|improve|implement|installation|appoint|appointment"
                            + "|commission|support|automate|develop|lead|build|provide|monitor"
                            + "|process|prepare|developing|building|working|managing|responsible"
                            + "|seeking|requires?|must|shall|ensure|create|analyse|collaborate"
                            + "|report|training|developed|review|operate|identify|own|repair"
                            + "|renewal)\\b");
    private static final Pattern SKIP =
            Pattern.compile(
                    "(?i)\\b(contact|phone|telephone|enquiries|email|apply now|recruiter"
                            + "|equal opportunit\\w*|accessibility|privacy|application process"
                            + "|see attached|disability|orientation|gender|inclusiv\\w*"
                            + "|discrimination|tender portal|our mission|we believe"
                            + "|interview process|click here|right to work|recruitment process"
                            + "|benefits package|your CV|social security|reasonable adjustments)\\b");
    private static final Pattern VOLUME =
            Pattern.compile(
                    "(?i)\\b[\\d,]+(?:\\.\\d+)?\\s*(?:million |thousand )?(?:users?"
                            + "|transactions?|hours?|sites?|records?|properties|applications?|units?"
                            + "|licences?|customers?|locations?|buildings?|requests?|systems?"
                            + "|schools?|students?|vehicles?|homes?|tonnes?|employees?|people|staff"
                            + "|devices?|accounts?|stores?|deliveries|invoices?|patients?"
                            + "|reports?)\\b");
    private static final Pattern PAY =
            Pattern.compile(
                    "(?i)(?:£|GBP\\s*)\\s*\\d[\\d,]*(?:\\.\\d+)?[kK]?(?:\\s*(?:-|–|—|to)\\s*(?:£|GBP)?\\s*\\d[\\d,]*(?:\\.\\d+)?[kK]?)?");

    static String clip(String s, int max) {
        String plain = Text.tidy(CONTACT.matcher(s).replaceAll("…"));
        if (plain.length() <= max) return plain;
        int cut = max - 1;
        if (Character.isHighSurrogate(plain.charAt(cut - 1))) cut--;
        return plain.substring(0, cut).stripTrailing() + "…";
    }

    private static String time(String value) {
        if (value.isBlank()) return null;
        return Instant.parse(value).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static String cleanHtml(String html) {
        var page = Jsoup.parseBodyFragment(Parser.unescapeEntities(html, false));
        page.select("script,style,form,footer,nav").remove();
        page.select("li,p,br,h1,h2,h3,h4").before(" • ");
        return page.text();
    }

    private static Map<String, Object> facts(String title, String description, boolean job) {
        String text = cleanHtml(description);
        if (job) {
            var start =
                    Pattern.compile(
                                    "(?i)(what you['’]ll (?:do|be doing|be working on)|your"
                                        + " (?:responsibilities|impact|role)|responsibilit(?:ies|y"
                                        + " will)|what you will do|key areas|day.to.day|you['’]ll"
                                        + " (?:spend|be responsible)|in this role)")
                            .matcher(text);
            if (start.find()) {
                text = text.substring(start.start());
            } else {
                var role =
                        Pattern.compile(
                                        "(?i)(about the role|the role|about the team|our .*? team"
                                                + " •)")
                                .matcher(text);
                if (role.find()) text = text.substring(role.start());
            }
            text =
                    text.split(
                                    "(?i)equal opportunit|the application journey|how we"
                                            + " hire|what.s in it for you|our interview process",
                                    2)[0];
        }
        var snippets = new LinkedHashSet<String>();
        String quantity = null;
        String terms = null;
        for (String part : text.split("[•\\n]|(?<=[.!?])\\s+(?=[A-Z0-9])")) {
            String value = clip(part, 245);
            if (value.length() < 24
                    || SKIP.matcher(value).find()
                    || value.endsWith(":")
                    || (job
                            && value.matches(
                                    "(?i).*(purpose-built for|we.re looking for|we are looking"
                                        + " for|bank of the future|together you.ll build|data"
                                        + " provided by|we.re on a mission|about our company|we.re"
                                        + " building a bank).*"))) {
                continue;
            }
            var volume = VOLUME.matcher(value);
            if (quantity == null && volume.find()) quantity = volume.group();
            if (snippets.size() < 3 && ACTION.matcher(value).find()) snippets.add(value);
            if (terms == null
                    && value.matches(
                            "(?i).*\\b(must|shall|minimum|mandatory|experience"
                                + " (?:with|in)|proficien\\w*|accreditation|certified|eligible|qualified)\\b.*")) {
                terms = value;
            }
        }
        if (snippets.isEmpty() && job) {
            for (String part : text.split("•")) {
                var value = clip(part, 220);
                if (value.length() > 45
                        && !SKIP.matcher(value).find()
                        && !value.contains("Purpose-built")) {
                    snippets.add(value);
                    break;
                }
            }
        }
        if (snippets.isEmpty() && !job && !text.isBlank() && !SKIP.matcher(clip(text, 180)).find()) {
            snippets.add(clip(text, 180));
        }
        var tags = DemandTopics.identify(title, text);
        return object(
                "sector",
                tags[0],
                "topic",
                tags[1],
                "tasks",
                snippets,
                "volume",
                quantity,
                "requirement",
                terms != null && !snippets.contains(terms) ? terms : null);
    }

    public static List<Entry> vacancies(String slug, JsonNode page) throws IOException {
        return vacancies(new Hiring.Board("", 0, "", slug, "greenhouse", slug), page);
    }

    public static List<Entry> vacancies(Hiring.Board board, JsonNode page) throws IOException {
        var jobs = page.path("jobs");
        if (!jobs.isArray()
                || jobs.isEmpty()
                || page.path("meta").path("total").asInt(jobs.size()) != jobs.size()) {
            throw new IOException("Empty or incomplete job board. Previous vacancies preserved.");
        }
        var entries = new ArrayList<Entry>();
        for (var job : jobs) {
            String id = job.path("id").asText("");
            String location = job.path("location").path("name").asText("");
            String title = clip(job.path("title").asText(""), 420);
            if (!id.matches(
                            board.provider().equals("greenhouse")
                                    ? "[0-9]{1,16}"
                                    : "[a-fA-F0-9-]{32,40}")
                    || title.isEmpty()
                    || location.isBlank()) {
                throw new IOException("Incomplete job board row");
            }
            if (!UK.matcher(location).find()
                    || (location.matches(
                                    "(?i).*(?:Ontario|Canada|United States|New England|New"
                                        + " London|Kentucky|New"
                                        + " Hampshire|Massachusetts|Connecticut|Australia|,"
                                        + " (?:AL|NH|MA|CT|RI|TN|ME|WA|CA|VA|PA|NY|KY|US|USA)\\b).*")
                            && !location.matches("(?i).*\\b(UK|United Kingdom)\\b.*"))) {
                continue;
            }
            String text = job.path("content").asText("");
            if (job.path("updated_at").asText("").isBlank()
                    || text.length() > 300000
                    || text.isBlank()) {
                throw new IOException("Missing or oversized job description");
            }
            var details = facts(title, text, true);
            details.put("location", clip(location, 145));
            String pay = null;
            for (String line : cleanHtml(text).split("•")) {
                var range = PAY.matcher(line);
                if (range.find()
                        && (line.matches(
                                        "(?is).*\\b(salary|base pay|compensation|pay range|per"
                                                + " annum)\\b.*")
                                || range.group().matches(".*(?:-|–|—|to).*"))
                        && !line.toLowerCase(Locale.ROOT).contains("budget")) {
                    pay = range.group();
                    break;
                }
            }
            details.put("pay", pay);
            entries.add(
                    new Entry(
                            id,
                            board.name(),
                            board.number(),
                            title,
                            board.jobUrl(id),
                            time(job.path("updated_at").asText("")),
                            null,
                            null,
                            details));
        }
        if (entries.isEmpty()) throw new NoUKJobs();
        return entries;
    }

    private static final Set<String> END =
            Set.of("tenderCancellation", "award", "contract", "contractTermination");

    public static Entry tender(JsonNode release) throws IOException {
        String ref = release.path("ocid").asText("");
        String notice = release.path("id").asText("");
        String date = time(release.path("date").asText(""));
        if (!ref.matches("[a-zA-Z0-9_.:-]{1,170}")
                || !notice.matches("\\d{6,8}-\\d{4}")
                || date == null
                || !release.path("tag").isArray()) {
            throw new IOException("Invalid notice identity");
        }
        var tags = new HashSet<String>();
        release.path("tag").forEach(tag -> tags.add(tag.asText()));
        var t = release.path("tender");
        boolean published =
                tags.contains("tender")
                        || tags.contains("tenderUpdate")
                        || tags.contains("tenderAmendment");
        String reason = null;
        String status = t.path("status").asText("");
        if (tags.contains("tenderCancellation") || "cancelled".equals(status)) {
            reason = "CANCELLED";
        } else if (!Collections.disjoint(tags, END)
                || Set.of("complete", "unsuccessful", "withdrawn").contains(status)) {
            reason = "ENDED";
        } else if (!published) {
            return null;
        }
        var buyer = release.path("buyer");
        String name = clip(buyer.path("name").asText(""), 295);
        String number = buyer.path("id").asText("").replaceFirst("^GB-COH-", "");
        if (!number.matches("(?:[A-Z]{2}\\d{6}|\\d{8})")) number = "";
        String title = clip(t.path("title").asText(""), 430);
        String deadline = time(t.path("tenderPeriod").path("endDate").asText(""));
        var interest = time(t.path("expressionOfInterestDeadline").asText(""));
        boolean expression =
                interest != null && (deadline == null || interest.compareTo(deadline) < 0);
        if (expression) deadline = interest;
        if (reason == null
                && (!"active".equals(status)
                        || deadline == null
                        || name.isBlank()
                        || title.isBlank())) {
            reason = "UNCONFIRMED";
        }
        Map<String, Object> details = null;
        if (reason == null) {
            String description = t.path("description").asText("");
            if (description.isBlank() && t.path("lots").size() == 1) {
                description = t.path("lots").get(0).path("description").asText("");
            }
            details =
                    facts(
                            title,
                            description.substring(0, Math.min(16000, description.length())),
                            false);
            var value = t.path("value");
            boolean gross = !value.path("amount").isNumber();
            var amount = value.path(gross ? "amountGross" : "amount");
            if (amount.isNumber()
                    && amount.asDouble() > 0
                    && value.path("currency").asText().matches("[A-Z]{3}")) {
                details.put("amount", amount.decimalValue().toPlainString());
                details.put("currency", value.path("currency").asText());
                details.put("gross", gross);
            }
            details.put("interest", expression);
            details.put("lots", t.path("lots").size());
            for (var lot : t.path("lots")) {
                if (lot.path("suitability").path("sme").asBoolean(false)) details.put("sme", true);
                if (t.path("lots").size() == 1) {
                    var period = lot.path("contractPeriod");
                    details.put("starts", period.path("startDate").asText(null));
                    details.put("ends", period.path("endDate").asText(null));
                }
            }
        }
        return new Entry(
                ref,
                name,
                number,
                title,
                BASE + "Notice/" + notice,
                date,
                deadline,
                reason,
                details);
    }

    @FunctionalInterface
    public interface Reader {
        JsonNode read(String url) throws IOException;
    }

    public static JsonNode download(String address) throws IOException {
        if (!address.startsWith(RELEASES + "?")) {
            throw new IOException("Unexpected evidence origin");
        }
        // A complete page is required. Never interpret a truncated body or HTTP failure as
        // withdrawals.
        var response =
                Jsoup.connect(address)
                        .userAgent("Ternvane (+https://ternvane.zhongjiehuang.com/)")
                        .header("Accept", "application/json")
                        .timeout(25000)
                        .maxBodySize(12_000_000)
                        .followRedirects(false)
                        .ignoreContentType(true)
                        .execute();
        if (response.statusCode() != 200) {
            throw new IOException("Feed response " + response.statusCode());
        }
        return JSON.readTree(response.bodyAsBytes());
    }

    public static List<Entry> fetch(String source, Instant from, Instant through, Reader reader)
            throws IOException {
        if (!"fts".equals(source)) throw new IOException("Not a procurement source");
        String url = RELEASES + "?updatedFrom=" + from + "&updatedTo=" + through + "&limit=50";
        var latest = new LinkedHashMap<String, Entry>();
        var seen = new HashSet<String>();
        while (!url.isEmpty()) {
            if (!url.startsWith(RELEASES + "?") || !seen.add(url) || seen.size() > 100) {
                throw new IOException("Incomplete or invalid Find a Tender pagination");
            }
            var page = reader.read(url);
            if (!page.path("releases").isArray()) {
                throw new IOException("Missing release collection");
            }
            for (var r : page.path("releases")) {
                Entry e = tender(r);
                if (e != null) {
                    latest.merge(
                            e.reference(),
                            e,
                            (a, b) -> a.published().compareTo(b.published()) >= 0 ? a : b);
                }
            }
            url = page.path("links").path("next").asText("");
        }
        return new ArrayList<>(latest.values());
    }
}
