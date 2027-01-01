package uk.employment.radar.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;

import static org.junit.jupiter.api.Assertions.*;

class HiringTest {
    @Test
    void admission() throws Exception {
        assertEquals(Hiring.key("Fixture Labs Limited"), Hiring.key("Fixture Labs"));
        assertArrayEquals(
                new String[] {"greenhouse", "fixture"},
                Hiring.target("https://boards.greenhouse.io/fixture/jobs/123"));
        assertNull(Hiring.target("https://jobs.lever.co.invalid/fixture"));
        assertNull(Hiring.target("https://jobs.lever.co/../internal"));
        for (String host :
                new String[] {
                    "127.0.0.1", "169.254.169.254", "10.1.0.1", "100.64.0.1", "::1", "192.168.1.1"
                }) {
            assertFalse(Careers.publicIp(InetAddress.getByName(host)));
        }
    }

    @Test
    void officialJobs() throws Exception {
        var mapper = new ObjectMapper();
        for (String provider : new String[] {"lever", "ashby"}) {
            var board =
                    new Hiring.Board("source", 9, "01234567", "Fixture Labs", provider, "fixture");
            String id = "00000000-1234-4321-8888-123456789abc";
            var jobs = mapper.createArrayNode();
            var row =
                    jobs.addObject()
                            .put("id", id)
                            .put("text", "Data Engineer")
                            .put("title", "Data Engineer")
                            .put("createdAt", 1700000000000L)
                            .put("publishedAt", "2026-04-01T00:00:00Z");
            String body =
                    "<p>Build automated data pipelines to detect duplicate customer"
                        + " records.</p><p>Salary £70,000 per annum</p>";
            row.put("description", body)
                    .put("descriptionHtml", body)
                    .put("hostedUrl", board.jobUrl(id))
                    .put("jobUrl", board.jobUrl(id));
            var categories = row.putObject("categories");
            var response =
                    provider.equals("lever") ? jobs : mapper.createObjectNode().set("jobs", jobs);
            for (String place : new String[] {"Manchester, NH", "New England", "London, Ontario"}) {
                row.put("location", place);
                categories.put("location", place);
                assertThrows(IOException.class, () -> Hiring.parse(board, response));
            }
            row.put("location", "London");
            categories.put("location", "London");
            var job = Hiring.parse(board, response).get(0);
            assertEquals(board.jobUrl(id), job.link());
            assertEquals(board.number(), job.number());
            assertNotNull(job.details().get("pay"));
            row.put("hostedUrl", "https://example.org/").put("jobUrl", "https://example.org/");
            assertThrows(IOException.class, () -> Hiring.parse(board, response));
            jobs.removeAll();
            assertThrows(IOException.class, () -> Hiring.parse(board, response));
        }
    }
}
