package ar.edu.utn.frc.tup.p4.coins.history;

import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Edge cases of the coins history over the real H2 coins schema: how dates leave and enter the API,
 * where a time window starts and ends, paging at its limits and the order of entries that share an
 * instant. It reuses the slice of {@link CoinsHistoryIntegrationTest}, so it adds no new context.
 */
@SpringBootTest(classes = CoinsHistoryIntegrationTest.HistoryIntegrationConfiguration.class,
        properties = "app.coins.history.enabled=true")
@AutoConfigureMockMvc
class CoinsHistoryEdgeCasesIntegrationTest {

    private static final String COHORT = "course-edge";
    private static final String STUDENT = "00000000-0000-4000-8000-0000000000e1";
    private static final String ROUTE = "/api/accounting/courses/" + COHORT + "/accounts/me/coins-movements";
    private static final UUID ACCOUNT = UUID.nameUUIDFromBytes("edge-account".getBytes());
    private static final Instant AT = Instant.parse("2026-09-19T20:22:00.123456Z");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private CoinsHistoryIntegrationTest.StubCoinsAccountPort accountPort;

    private JdbcTemplate jdbc;

    @BeforeEach
    void freshAccount() {
        jdbc = new JdbcTemplate(dataSource);
        accountPort.clear();
        LedgerCleanup.delete(jdbc, "delete from coins_ledgers");
        jdbc.update("delete from student_accounts");
        accountPort.seed(ACCOUNT, STUDENT, COHORT, true);
        jdbc.update("insert into student_accounts (id) values (?)", ACCOUNT);
    }

    // ---- how dates leave the API ----

    @Test
    void createdDatetimeIsAnIso8601StringInUtcAndKeepsItsMicroseconds() throws Exception {
        seed("10.00", "10.00", AT);

        history(ROUTE)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].created_datetime").isString())
                .andExpect(jsonPath("$.content[0].created_datetime").value("2026-09-19T20:22:00.123456Z"));
    }

    @Test
    void aWholeSecondIsWrittenWithoutFractionAndNeverAsAnEpochNumber() throws Exception {
        seed("10.00", "10.00", Instant.parse("2026-09-19T20:22:00Z"));

        history(ROUTE)
                .andExpect(jsonPath("$.content[0].created_datetime").isString())
                .andExpect(jsonPath("$.content[0].created_datetime").value("2026-09-19T20:22:00Z"));
    }

    @Test
    void amountsKeepTheirTwoDecimalsInTheJson() throws Exception {
        seed("10.00", "10.00", AT);

        history(ROUTE)
                .andExpect(content().string(containsString("\"amount\":10.00")))
                .andExpect(content().string(containsString("\"balance_after\":10.00")));
    }

    // ---- the time window ----

    @Test
    void theWindowStartsInclusiveAndEndsExclusiveAtMicrosecondPrecision() throws Exception {
        seed("10.00", "10.00", AT);

        assertEntries(ROUTE + "?from=2026-09-19T20:22:00.123456Z", 1);
        assertEntries(ROUTE + "?from=2026-09-19T20:22:00.123457Z", 0);
        assertEntries(ROUTE + "?to=2026-09-19T20:22:00.123456Z", 0);
        assertEntries(ROUTE + "?to=2026-09-19T20:22:00.123457Z", 1);
    }

    @Test
    void anOffsetIsConvertedToUtcBeforeComparing() throws Exception {
        seed("10.00", "10.00", AT);

        // 23:22:00+03:00 is 20:22:00Z, a hair before the entry; 23:22:01+03:00 is after it.
        assertWindow("from", "2026-09-19T23:22:00+03:00", 1);
        assertWindow("from", "2026-09-19T23:22:01+03:00", 0);
        assertWindow("to", "2026-09-19T23:22:00.123456+03:00", 0);
        assertWindow("to", "2026-09-19T23:22:00.123457+03:00", 1);
        assertWindow("from", "2026-09-19T17:22:00-03:00[America/Argentina/Buenos_Aires]", 1);
    }

    @Test
    void aMinusZeroOffsetIsAcceptedAsUtc() throws Exception {
        seed("10.00", "10.00", AT);

        assertWindow("from", "2026-09-19T20:22:00-00:00", 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"from", "to"})
    void aWindowBoundWithoutAZoneIsRejectedAsAValidationError(String bound) throws Exception {
        seed("10.00", "10.00", AT);

        history(get(ROUTE).param(bound, "2026-09-01T00:00:00"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.detail").value("Invalid value for parameter '" + bound + "'"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "2026-09-01", "2026-09-01 00:00:00Z", "1700000000", "  2026-09-01T00:00:00Z  ", "not-a-date",
            "2026-02-30T00:00:00Z", "2026-13-01T00:00:00Z", "2026-09-19T24:00:00Z", "2026-09-19T20:22:60Z",
            "2026-09-19T20:22:00+0000", "2026-09-19T20:22:00[UTC]", "Z", "null", "NaN"})
    void aMalformedOrImpossibleDateIsAClientErrorNeverAServerError(String value) throws Exception {
        history(get(ROUTE).param("from", value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        history(get(ROUTE).param("to", value))
                .andExpect(status().isBadRequest());
    }

    @Test
    void theSecondsOfABoundAreOptionalAsIso8601Allows() throws Exception {
        seed("10.00", "10.00", AT);

        assertWindow("from", "2026-09-19T20:22Z", 1);
        assertWindow("from", "2026-09-19T20:23Z", 0);
    }

    @Test
    void anEmptyBoundIsTheSameAsNoBound() throws Exception {
        seed("10.00", "10.00", AT);

        assertEntries(ROUTE + "?from=&to=", 1);
    }

    @Test
    void anEmptyOrInvertedWindowIsRejectedEvenWhenTheZonesDiffer() throws Exception {
        seed("10.00", "10.00", AT);

        // Same instant written in two zones is an empty window.
        history(get(ROUTE).param("from", "2026-09-19T20:22:00Z").param("to", "2026-09-19T23:22:00+03:00"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        // One nanosecond apart is a valid window.
        history(get(ROUTE).param("from", "2026-09-19T20:22:00.000000000Z")
                .param("to", "2026-09-19T20:22:00.000000001Z"))
                .andExpect(status().isOk());
    }

    @Test
    void datesAtTheExtremesOfTheCalendarAreValidAndNeverAServerError() throws Exception {
        seed("10.00", "10.00", AT);

        assertWindow("from", "+999999999-12-31T23:59:59Z", 0);
        assertWindow("to", "-999999999-01-01T00:00:00Z", 0);
        assertWindow("from", "-999999999-01-01T00:00:00Z", 1);
        assertWindow("from", "0000-01-01T00:00:00Z", 1);
    }

    @Test
    void unknownQueryParametersAreIgnored() throws Exception {
        seed("10.00", "10.00", AT);

        assertEntries(ROUTE + "?unknown=1&sort=amount,asc", 1);
    }

    // ---- paging ----

    @ParameterizedTest
    @ValueSource(strings = {"1", "20", "100", "020"})
    void thePageSizesWithinTheLimitsAreAccepted(String size) throws Exception {
        history(get(ROUTE).param("size", size))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(Integer.parseInt(size)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "-5", "101", "1000", "2147483647", "2147483648", "abc", "1.5", "1e1", "+1x"})
    void thePageSizesOutsideTheLimitsAreRejectedAndNameTheParameter(String size) throws Exception {
        history(get(ROUTE).param("size", size))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "-2147483648", "2147483648", "abc", "1.5"})
    void aNegativeOrNonNumericPageIsRejected(String page) throws Exception {
        history(get(ROUTE).param("page", page))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void aPageBeyondTheLastIsEmptyButKeepsTheTotals() throws Exception {
        seed("10.00", "10.00", AT);

        history(get(ROUTE).param("page", "1").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.total_elements").value(1))
                .andExpect(jsonPath("$.total_pages").value(1));
    }

    @Test
    void theLargestPossiblePageNumberWithTheSmallestSizeDoesNotFail() throws Exception {
        seed("10.00", "10.00", AT);

        history(get(ROUTE).param("page", "2147483647").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.total_elements").value(1));
    }

    /**
     * A page number so large that page * size does not fit in an int is an empty page with the real
     * total, never a 500 nor a 400: the same contract as every paginated endpoint (B14 of the
     * 2026-11-04 audit). PageOffset computes the offset in a long.
     */
    @ParameterizedTest
    @ValueSource(strings = {"2147483647:2", "21474837:100", "1073741824:2", "2147483647:100"})
    void aHugePageNumberIsAnEmptyPage(String pageAndSize) throws Exception {
        seed("10.00", "10.00", AT);
        String[] parts = pageAndSize.split(":");

        history(get(ROUTE).param("page", parts[0]).param("size", parts[1]))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.total_elements").value(1));
    }

    @Test
    void walkingEveryPageReturnsEachEntryOnceEvenWhenTheyShareTheSameInstant() throws Exception {
        List<String> expected = new ArrayList<>();
        for (int index = 0; index < 25; index++) {
            UUID id = UUID.nameUUIDFromBytes(("tie-" + index).getBytes());
            seedWithId(id, "1.00", "1.00", AT);
            expected.add(id.toString());
        }
        // Newest first, ties broken by id descending, as the query orders them.
        expected.sort(Comparator.reverseOrder());

        List<String> walked = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            MvcResult result = history(get(ROUTE).param("page", String.valueOf(page)).param("size", "10"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total_elements").value(25))
                    .andExpect(jsonPath("$.total_pages").value(3))
                    .andReturn();
            walked.addAll(idsOf(result));
        }

        assertEquals(25, new HashSet<>(walked).size(), "no entry may repeat or go missing across pages");
        assertEquals(expected, walked);
    }

    @Test
    void entriesComeNewestFirstEvenWhenTheyDifferByAMicrosecond() throws Exception {
        UUID older = UUID.nameUUIDFromBytes("older".getBytes());
        UUID newer = UUID.nameUUIDFromBytes("newer".getBytes());
        seedWithId(older, "1.00", "1.00", AT);
        seedWithId(newer, "2.00", "3.00", AT.plusNanos(1_000));

        MvcResult result = history(ROUTE).andExpect(status().isOk()).andReturn();

        assertEquals(List.of(newer.toString(), older.toString()), idsOf(result));
    }

    // ---- reversal markers ----

    @Test
    void anOriginalStillShowsItsReversalWhenTheWindowLeavesTheReversalOut() throws Exception {
        UUID original = UUID.nameUUIDFromBytes("original".getBytes());
        UUID reversal = UUID.nameUUIDFromBytes("reversal".getBytes());
        seedWithId(original, "100.00", "100.00", Instant.parse("2026-09-01T10:00:00Z"));
        seedReversal(reversal, original, "-100.00", "0.00", Instant.parse("2026-09-03T10:00:00Z"));

        history(get(ROUTE).param("from", "2026-09-01T00:00:00Z").param("to", "2026-09-02T00:00:00Z"))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(original.toString()))
                .andExpect(jsonPath("$.content[0].reversed_by_entry_id").value(reversal.toString()));
    }

    @Test
    void aReversalPointsBackAtItsOriginalEvenWhenTheWindowLeavesTheOriginalOut() throws Exception {
        UUID original = UUID.nameUUIDFromBytes("original-2".getBytes());
        UUID reversal = UUID.nameUUIDFromBytes("reversal-2".getBytes());
        seedWithId(original, "100.00", "100.00", Instant.parse("2026-09-01T10:00:00Z"));
        seedReversal(reversal, original, "-100.00", "0.00", Instant.parse("2026-09-03T10:00:00Z"));

        history(get(ROUTE).param("from", "2026-09-02T00:00:00Z"))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(reversal.toString()))
                .andExpect(jsonPath("$.content[0].reversion_of_id").value(original.toString()))
                .andExpect(jsonPath("$.content[0].reversed_by_entry_id").doesNotExist());
    }

    @Test
    void theTotalCountsEveryEntryOfTheWindowIncludingReversals() throws Exception {
        UUID original = UUID.nameUUIDFromBytes("original-3".getBytes());
        seedWithId(original, "100.00", "100.00", Instant.parse("2026-09-01T10:00:00Z"));
        seedReversal(UUID.nameUUIDFromBytes("reversal-3".getBytes()), original, "-100.00", "0.00",
                Instant.parse("2026-09-03T10:00:00Z"));

        history(ROUTE)
                .andExpect(jsonPath("$.total_elements").value(2))
                .andExpect(jsonPath("$.content.length()").value(2));
    }

    // ---- helpers ----

    private ResultActions history(String url) throws Exception {
        return history(get(url));
    }

    private ResultActions history(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request
                .header("X-Principal-Type", "user")
                .header("X-User-Id", STUDENT)
                .header("X-User-Roles", "ALUMNO"));
    }

    private void assertEntries(String url, int expected) throws Exception {
        history(url)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(expected));
    }

    private void assertWindow(String bound, String value, int expected) throws Exception {
        history(get(ROUTE).param(bound, value))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(expected));
    }

    private List<String> idsOf(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString();
        List<String> ids = new ArrayList<>();
        com.fasterxml.jackson.databind.JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(body).get("content");
        node.forEach(entry -> ids.add(entry.get("id").asText()));
        return ids;
    }

    private void seed(String amount, String balance, Instant at) {
        seedWithId(UUID.randomUUID(), amount, balance, at);
    }

    private void seedWithId(UUID id, String amount, String balance, Instant at) {
        OffsetDateTime createdAt = OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
        jdbc.update("insert into coins_ledgers (id, account_id, amount, balance_after, movement_type, "
                        + "source_reference_id, description, created_datetime, created_user, "
                        + "last_updated_datetime, last_updated_user, is_active) values (?,?,?,?,?,?,?,?,?,?,?,?)",
                id, ACCOUNT, new BigDecimal(amount), new BigDecimal(balance), "CHALLENGE_CREDIT", "ch-edge",
                "seeded", createdAt, "system", createdAt, "system", true);
    }

    private void seedReversal(UUID id, UUID original, String amount, String balance, Instant at) {
        OffsetDateTime createdAt = OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
        jdbc.update("insert into coins_ledgers (id, account_id, amount, balance_after, movement_type, "
                        + "source_reference_id, reversion_of_id, performed_by_actor_id, performed_by_actor_role, "
                        + "description, created_datetime, created_user, last_updated_datetime, "
                        + "last_updated_user, is_active) values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, ACCOUNT, new BigDecimal(amount), new BigDecimal(balance), "COINS_REVERSAL", "ch-edge",
                original, UUID.nameUUIDFromBytes("admin".getBytes()), "ADMIN", "reversal", createdAt, "system",
                createdAt, "system", true);
    }
}
