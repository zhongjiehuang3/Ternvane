package uk.employment.radar.source;

import com.fasterxml.jackson.databind.JsonNode;
import uk.employment.radar.model.Db;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.*;
import java.util.*;

import static uk.employment.radar.model.Db.*;

public final class CompanyApi {
    private static final String ROOT = "https://api.company-information.service.gov.uk";
    private final Db db;
    private final String key;
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private long nextRequest;

    public CompanyApi(Db db) {
        this.db = db;
        key = db.config.get("companies.house.api.key", "");
    }

    public boolean enabled() {
        return !key.isBlank();
    }

    public void verify(String company) throws Exception {
        if (!enabled()) throw new IllegalStateException("No Companies House API key is configured");
        validate(company);
        String root = "/company/" + company;
        request(root, false);
        request(root + "/filing-history?category=accounts&items_per_page=25", true);
    }

    private static void validate(String company) {
        if (company == null || !company.matches("[A-Z0-9]{8}")) {
            throw new IllegalArgumentException("Enter a valid Companies House number");
        }
    }

    private void request(String resource, boolean filings) throws Exception {
        var cached = db.read(c -> one(c, "SELECT * FROM api_cache WHERE resource_key=?", resource));
        if (cached != null
                && Instant.parse(str(cached, "stored_at"))
                        .plus(Duration.ofDays(7))
                        .isAfter(Instant.now())) {
            return;
        }
        var builder =
                HttpRequest.newBuilder(URI.create(ROOT + resource))
                        .timeout(Duration.ofSeconds(30))
                        .header("Accept", "application/json")
                        .header(
                                "Authorization",
                                "Basic "
                                        + Base64.getEncoder()
                                                .encodeToString(
                                                        (key + ":")
                                                                .getBytes(StandardCharsets.UTF_8)));
        for (int attempt = 0; attempt < 3; attempt++) {
            var response = send(builder.build());
            int status = response.statusCode();
            if (status == 200 || status == 404) {
                var body =
                        status == 404
                                ? object("status", "Not found")
                                : prune(JSON.readTree(response.body()), filings);
                db.transaction(
                        c -> {
                            update(c, "DELETE FROM api_cache WHERE resource_key=?", resource);
                            update(
                                    c,
                                    "INSERT INTO api_cache VALUES (?,?,?,?)",
                                    resource,
                                    status,
                                    now(),
                                    encode(body));
                            return null;
                        });
                return;
            }
            if (status == 429) {
                String wait = response.headers().firstValue("retry-after").orElse("300");
                long delay = wait.matches("\\d{1,5}") ? Long.parseLong(wait) : 300;
                Thread.sleep(1000 * Math.max(1, Math.min(delay, 300)));
            } else if (status >= 500) {
                Thread.sleep((1L << attempt) * 1000);
            } else {
                throw new IOException("Companies House API returned HTTP " + status);
            }
        }
        throw new IOException("Companies House API retry limit reached");
    }

    private synchronized HttpResponse<String> send(HttpRequest request)
            throws IOException, InterruptedException {
        long remaining = nextRequest - System.currentTimeMillis();
        if (remaining > 0) Thread.sleep(remaining);
        // At most one request per 650ms for this application. The sync worker holds the
        // cluster-wide lock.
        nextRequest = System.currentTimeMillis() + 650;
        return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static Map<String, Object> prune(JsonNode input, boolean filings) {
        if (filings) {
            List<Map<String, Object>> documents = new ArrayList<>();
            for (JsonNode item : input.path("items")) {
                documents.add(
                        object(
                                "date",
                                text(item, "date"),
                                "type",
                                text(item, "type"),
                                "description",
                                text(item, "description"),
                                "transaction_id",
                                text(item, "transaction_id")));
            }
            return object("total", input.path("total_count").asInt(), "filings", documents);
        }
        var aliases = new ArrayList<Map<String, Object>>();
        for (JsonNode name : input.path("previous_company_names")) {
            aliases.add(object("name", text(name, "name"), "ceased_on", text(name, "ceased_on")));
        }
        return object(
                "company_number",
                text(input, "company_number"),
                "company_name",
                text(input, "company_name"),
                "company_status",
                text(input, "company_status"),
                "jurisdiction",
                text(input, "jurisdiction"),
                "date_of_creation",
                text(input, "date_of_creation"),
                "date_of_cessation",
                text(input, "date_of_cessation"),
                "accounts_due",
                text(input.path("accounts").path("next_accounts"), "due_on"),
                "confirmation_due",
                text(input.path("confirmation_statement"), "next_due"),
                "previous_names",
                aliases);
    }

    private static String text(JsonNode node, String property) {
        if (node.path(property).isTextual()) {
            return node.path(property).textValue();
        }
        return null;
    }
}
