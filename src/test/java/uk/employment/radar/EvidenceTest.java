package uk.employment.radar;

import org.junit.jupiter.api.Test;
import uk.employment.radar.model.Text;
import uk.employment.radar.service.EmployerAnalysis;
import uk.employment.radar.source.*;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static uk.employment.radar.source.SponsorRegister.*;

class EvidenceTest {
    // In-memory test facts with no real company identifier or persistent records.
    private static String xml(String currency, String start, String wages, String employees) {
        return """
          <xbrli:xbrl>
            <xbrli:context id="p">
              <xbrli:entity><xbrli:identifier>TESTONLY</xbrli:identifier></xbrli:entity>
              <xbrli:period><xbrli:startDate>%s</xbrli:startDate><xbrli:endDate>2025-12-31</xbrli:endDate></xbrli:period>
            </xbrli:context>
            <xbrli:unit id="money"><xbrli:measure>iso4217:%s</xbrli:measure></xbrli:unit>
            <xbrli:unit id="people"><xbrli:measure>xbrli:pure</xbrli:measure></xbrli:unit>
            <uk:StaffCosts contextRef="p" unitRef="money">135000</uk:StaffCosts>
            <uk:SocialSecurityCosts contextRef="p" unitRef="money">15000</uk:SocialSecurityCosts>
            <uk:PensionCosts contextRef="p" unitRef="money">10000</uk:PensionCosts>
            %s
            <uk:AverageNumberEmployeesDuringPeriod contextRef="p" unitRef="people">%s</uk:AverageNumberEmployeesDuringPeriod>
          </xbrli:xbrl>
          """.formatted(start, currency, wages, employees);
    }

    private static final String WAGES =
            "<ix:nonFraction contextRef=\"p\" name=\"uk:WagesSalaries\" unitRef=\"money\" "
                    + "scale=\"3\">110</ix:nonFraction>";

    private static AccountsParser.Report read(String xml) throws Exception {
        return AccountsParser.parse(
                        xml.getBytes(StandardCharsets.UTF_8), "test.xml", "TESTONLY", "2025-12-31")
                .getFirst();
    }

    @Test
    void costsAreSeparateAndScaleIsHonoured() throws Exception {
        var report = read(xml("GBP", "2025-01-01", WAGES, "2"));
        assertEquals(55000, report.wageReference());
        assertEquals(110000, report.metrics().get("wages"));
        assertEquals(135000, report.metrics().get("staff_costs"));
        assertEquals(10000, report.metrics().get("pension"));
        assertEquals(15000, report.metrics().get("social_security"));
        assertNull(report.filedOn());
    }

    @Test
    void unknownsStayUnknown() throws Exception {
        assertNull(read(xml("GBP", "2025-01-01", "", "2")).wageReference());
        assertNull(read(xml("USD", "2025-01-01", WAGES, "2")).wageReference());
        assertNull(read(xml("GBP", "2025-01-01", WAGES, "0")).wageReference());
        assertNull(read(xml("GBP", "2025-06-01", WAGES, "2")).wageReference());

        var scaledHeadcount = xml("GBP", "2025-01-01", WAGES, "2")
                .replace("unitRef=\"people\"", "unitRef=\"people\" scale=\"-2\"");
        assertNull(read(scaledHeadcount).wageReference());

        var conflictingWages =
                xml("GBP", "2025-01-01", WAGES + WAGES.replace(">110<", ">120<"), "2");
        assertNull(read(conflictingWages).wageReference());
    }

    @Test
    void noCrossEntityOrCrossScopeComparison() throws Exception {
        var filing = xml("GBP", "2025-01-01", WAGES, "2");
        assertTrue(
                AccountsParser.parse(
                                filing.getBytes(StandardCharsets.UTF_8),
                                "test.xml",
                                "DIFFTEST",
                                "2025-12-31")
                        .isEmpty());

        var current = report(2025, "GBP", "ENTITY");
        assertTrue(EmployerAnalysis.comparable(current, report(2024, "GBP", "ENTITY")));
        assertFalse(EmployerAnalysis.comparable(current, report(2024, "GBP", "GROUP")));
        assertFalse(EmployerAnalysis.comparable(current, report(2024, "EUR", "ENTITY")));
        assertFalse(EmployerAnalysis.comparable(current, report(2023, "GBP", "ENTITY")));
        assertNull(EmployerAnalysis.growth(12., 0.));
        assertNull(EmployerAnalysis.growth(null, 1.));
    }

    private EmployerAnalysis.Report report(int year, String currency, String scope) {
        return new EmployerAnalysis.Report(
                1, year + "-01-01", year + "-12-31", null, null, currency, scope, "test", true, null,
                Map.of());
    }

    @Test
    void similarAndConflictingNamesAreNeverAutoAccepted() {
        var candidates = new BasicCompanies.Ballot();
        candidates.offer(new BasicCompanies.Candidate(
                "TEST0001", "Test only", "", "NAME_REVIEW", .74, false));
        assertNull(candidates.decision().number());
        assertEquals("REVIEW", candidates.decision().method());

        candidates.offer(new BasicCompanies.Candidate(
                "TEST0002", "Test only", "", "EXACT_LEGAL_NAME", .97, true));
        candidates.offer(new BasicCompanies.Candidate(
                "TEST0003", "Test only", "", "EXACT_LEGAL_NAME", .97, true));
        assertNull(candidates.decision().number());
        assertEquals("CONFLICT", candidates.decision().method());

        assertEquals(Text.legal("Example Limited").core(), Text.legal("EXAMPLE LTD.").core());
        assertEquals(Text.legal("Example Limited").suffix(), Text.legal("EXAMPLE LTD.").suffix());
        assertNotEquals(key("A", "London", ""), key("A", "York", ""));
    }

    @Test
    void routeAndRatingMustBePaired() {
        var aRated = new Pair(A, SKILLED);
        var alternate = new Pair(A, "Scale-up");
        var bRated = new Pair(B, SKILLED);
        assertTrue(difference(Set.of(aRated), Set.of(bRated, alternate)).contains("A_TO_B"));
        assertTrue(difference(Set.of(alternate), Set.of(bRated, alternate)).contains("SKILLED_ADDED"));
        assertTrue(difference(Set.of(aRated, alternate), Set.of(alternate)).contains("SKILLED_REMOVED"));
    }

    @Test
    void officialNamesAreParsedWithoutHardcodedCount() {
        assertEquals(
                LocalDate.of(2026, 12, 11),
                Official.dateIn("BasicCompanyDataAsOneFile-2026-12-11.zip"));
        assertEquals(
                YearMonth.of(2026, 11),
                Official.coveredMonth("Accounts_Monthly_Data-November2026.zip"));
        assertNull(Official.dateIn("not-a-date"));
        assertFalse(AccountsParser.annual(null, "2025-12-31"));
    }
}
