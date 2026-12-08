package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The economy reports, end to end (docs/test-plans/09 ECO-06 and ECO-09): they are only aggregates, never an
 * identifier of a student or an account, and each answer is one photo of the cohort even while money moves.
 */
class CourseEconomyEndToEndMySqlIntegrationTest extends AbstractAccountingEndToEndTest {

    private static final String ORG = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final int WRITES = 30;
    private static final long WAIT_SECONDS = 120;

    // ECO-06
    @Test
    void noEconomyReportCarriesTheIdOfAStudentOrOfAnAccount() throws Exception {
        String course = UUID.randomUUID().toString();
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < 3; index++) {
            Fixture account = enroll(ORG, UUID.randomUUID().toString(), course);
            ids.add(account.student());
            ids.add(account.id().toString());
            credit(account, "25.00");
            String order = UUID.randomUUID().toString();
            dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account, holdCreate(account, order, "5.00"));
            ids.add(holdOf(order));
        }

        for (String route : List.of("/courses/{c}/economy/summary", "/courses/{c}/economy/timeline?granularity=day",
                "/economy/summary")) {
            String body = mvc.perform(asProfessorOrAdmin(route, course)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            for (String id : ids) {
                assertTrue(!body.contains(id), route + " exposes the id " + id);
            }
            assertTrue(!body.contains("student_id") && !body.contains("account_id"), route + ": " + body);
        }
    }

    // ECO-09: earned - spent is the money in circulation in every answer, whatever is being written meanwhile.
    @Test
    void everySummaryIsOnePhotoEvenWhileCoinsAreCreditedAndSpent() throws Exception {
        String course = UUID.randomUUID().toString();
        List<Fixture> accounts = new ArrayList<>();
        for (int index = 0; index < 3; index++) {
            Fixture account = enroll(ORG, UUID.randomUUID().toString(), course);
            credit(account, "100.00");
            accounts.add(account);
        }
        // Event ids tracked here, before the threads: the tracker is not thread-safe.
        List<String> credits = new ArrayList<>();
        List<String> creates = new ArrayList<>();
        List<String> confirms = new ArrayList<>();
        for (int index = 0; index < WRITES; index++) {
            credits.add(trackEvent(UUID.randomUUID().toString()));
            creates.add(trackEvent(UUID.randomUUID().toString()));
            confirms.add(trackEvent(UUID.randomUUID().toString()));
        }

        ExecutorService writer = Executors.newSingleThreadExecutor(TestOrganizations.TEST_ORGANIZATION_THREADS);
        int reads = 0;
        try {
            Future<?> writing = writer.submit(() -> {
                for (int index = 0; index < WRITES; index++) {
                    Fixture account = accounts.get(index % accounts.size());
                    deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                            completed(account, UUID.randomUUID().toString(), "APPROVED", "10.00", null),
                            credits.get(index));
                    String order = UUID.randomUUID().toString();
                    deliver(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account,
                            holdCreate(account, order, "4.00"), creates.get(index));
                    deliver(ACCOUNTING_EVENTS, "HOLD_CONFIRM_REQUESTED", MARKET, account,
                            "{\"hold_id\": \"" + holdOf(order) + "\"}", confirms.get(index));
                }
            });
            // Bounded: a writer stuck on a lock fails the test at the deadline instead of hanging it.
            long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(WAIT_SECONDS);
            while (!writing.isDone() && System.currentTimeMillis() < deadline) {
                assertOnePhoto(course);
                reads++;
                TimeUnit.MILLISECONDS.sleep(20);
            }
            writing.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            writer.shutdownNow();
        }
        assertTrue(reads > 0, "at least one summary was read while writing");

        // And the last photo has every write.
        JsonNode coins = summary(course).path("coins");
        assertEquals(0, new BigDecimal("600.00").compareTo(coins.path("earned").decimalValue()));
        assertEquals(0, new BigDecimal("120.00").compareTo(coins.path("spent").decimalValue()));
        assertEquals(0, new BigDecimal("480.00").compareTo(coins.path("in_circulation").decimalValue()));
    }

    // ECO-01: every kind of movement, each on the side the model says.
    @Test
    void theSummaryPutsEveryMovementOnItsSideAndEarnedMinusSpentIsTheMoneyInCirculation() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        credit(account, "100.00");
        chargeOrder(account, "DIRECT_PURCHASE", "10.00", "");
        chargeOrder(account, "AUCTION_BID", "20.00", ", \"ttl_seconds\": 1800");
        collective(account, "5.00", "GOAL_REACHED");
        collective(account, "6.00", "GOAL_FORFEITED");
        String graded = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, graded, "APPROVED", "50.00", null));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, graded, 2, "DISAPPROVE", "0"));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, graded, 3, "APPROVED", "30.00"));
        String reversed = UUID.randomUUID().toString();
        String closure = completed(account, reversed, "APPROVED", "40.00", null);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account,
                holdCreate(account, UUID.randomUUID().toString(), "7.00"));

        JsonNode coins = summary(account.course()).path("coins");

        assertAmount("130.00", coins.path("earned"), "100 + 50 - 50 + 30 + 40 - 40");
        assertAmount("41.00", coins.path("spent"), "the four debits, in positive");
        assertAmount("7.00", coins.path("reserved"), "a pending hold is not spent");
        assertAmount("89.00", coins.path("in_circulation"), "earned - spent");
    }

    // ECO-02: the window only bounds what comes from the ledger.
    @Test
    void aWindowOnlyBoundsWhatComesFromTheLedger() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        credit(account, "25.00");
        chargeOrder(account, "DIRECT_PURCHASE", "5.00", "");
        loseALife(account);

        JsonNode inTheFuture = mapper.readTree(mvc.perform(asProfessor(get(API + "/courses/{c}/economy/summary",
                        account.course()), ORG)
                        .param("from", Instant.now().plus(1, ChronoUnit.DAYS).toString())
                        .param("to", Instant.now().plus(2, ChronoUnit.DAYS).toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        assertAll(
                () -> assertAmount("0", inTheFuture.path("coins").path("earned"), "earned"),
                () -> assertAmount("0", inTheFuture.path("coins").path("spent"), "spent"),
                () -> assertEquals(0, inTheFuture.path("lives").path("lost_total").asInt()),
                () -> assertAmount("20.00", inTheFuture.path("coins").path("in_circulation"), "the photo of now"),
                () -> assertAmount("20.00", inTheFuture.path("coins").path("average_per_student"), "the photo of now"));
    }

    // ECO-03: each loss counts 1, also the one whose entry is 0, and a recovery adjustment is not a loss.
    @Test
    void eachLossCountsOneWhateverItsEntryAndARecoveryAdjustmentIsNotALoss() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String approved = UUID.randomUUID().toString();
        reserve(account, approved).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, approved, "APPROVED", "0", null));
        for (int lost = 0; lost < INITIAL_LIVES; lost++) {
            loseALife(account);
        }
        assertEquals(0, intColumn(account, "current_lives"));
        // With no lives left the entry of this loss is worth 0, and it still counts.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, approved, 2, "DISAPPROVE", "0"));
        String recovered = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, recovered, "APPROVED"));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, recovered, 2, "DISAPPROVE", "0"));

        JsonNode lives = summary(account.course()).path("lives");

        assertAll(
                () -> assertEquals(INITIAL_LIVES + 1, lives.path("lost_total").asInt()),
                () -> assertEquals(1, lives.path("students_without_lives").asInt()));
    }

    // ECO-04 and ECO-05
    @Test
    void anInactiveAccountCountsInTheTotalsButNotInTheAveragesAndWithoutAccountsThereIsNoData() throws Exception {
        String course = UUID.randomUUID().toString();
        assertEquals("NO_DATA", summary(course).path("status").asText());

        Fixture first = enroll(ORG, UUID.randomUUID().toString(), course);
        Fixture second = enroll(ORG, UUID.randomUUID().toString(), course);
        Fixture gone = enroll(ORG, UUID.randomUUID().toString(), course);
        credit(first, "10.00");
        credit(second, "30.00");
        credit(gone, "100.00");
        unenroll(ORG, gone);

        JsonNode summary = summary(course);
        assertAll(
                () -> assertEquals("AVAILABLE", summary.path("status").asText()),
                () -> assertEquals(3, summary.path("accounts").path("total").asInt()),
                () -> assertEquals(2, summary.path("accounts").path("active").asInt()),
                () -> assertAmount("140.00", summary.path("coins").path("in_circulation"), "with the inactive one"),
                () -> assertAmount("20.00", summary.path("coins").path("average_per_student"), "only the active ones"));

        unenroll(ORG, first);
        unenroll(ORG, second);
        JsonNode nobodyActive = summary(course);
        assertAll(
                () -> assertTrue(nobodyActive.path("coins").path("average_per_student").isNull(), "null, never 0"),
                () -> assertTrue(nobodyActive.path("lives").path("average_per_student").isNull(), "null, never 0"));
    }

    // ECO-07 and ECO-08. The filling of a gap between periods is in CourseEconomyRepositoryMySqlIntegrationTest:
    // here every movement is from today, and a ledger entry cannot be backdated.
    @Test
    void theTimelineUsesTheFormatOfItsGranularityAddsUpToTheSummaryAndValidatesItsParameters() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        credit(account, "25.00");
        chargeOrder(account, "DIRECT_PURCHASE", "5.00", "");
        loseALife(account);
        String route = API + "/courses/{c}/economy/timeline";
        Map<String, String> formats = Map.of("day", "\\d{4}-\\d{2}-\\d{2}", "week", "\\d{4}-W\\d{2}",
                "month", "\\d{4}-\\d{2}");

        for (Map.Entry<String, String> format : formats.entrySet()) {
            JsonNode point = mapper.readTree(mvc.perform(asProfessor(get(route, account.course()), ORG)
                            .param("granularity", format.getKey()))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("points").get(0);
            assertTrue(point.path("period").asText().matches(format.getValue()), point.toString());
            assertAmount("25.00", point.path("coins_earned"), format.getKey());
            assertAmount("5.00", point.path("coins_spent"), format.getKey());
            assertEquals(1, point.path("lives_lost").asInt(), format.getKey());
        }

        mvc.perform(asProfessor(get(route, account.course()), ORG).param("granularity", "year"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"));
        mvc.perform(asProfessor(get(route, account.course()), ORG)
                        .param("from", Instant.now().toString())
                        .param("to", Instant.now().minus(1, ChronoUnit.DAYS).toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"));
    }

    // ECO-12
    @Test
    void whoCoursesDoesNotConfirmCannotReadTheEconomyOfACohort() throws Exception {
        String course = UUID.randomUUID().toString();
        when(courses.hasAccess(any(), anyString(), any())).thenReturn(false);

        mvc.perform(asProfessor(get(API + "/courses/{c}/economy/summary", course), ORG))
                .andExpect(status().isForbidden());
        mvc.perform(asAdmin(get(API + "/courses/{c}/economy/summary", course), ORG))
                .andExpect(status().isForbidden());
    }

    // ECO-13
    @Test
    void everyEconomyQueryLeavesItsAuditLine() throws Exception {
        String course = UUID.randomUUID().toString();
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            mvc.perform(asProfessor(get(API + "/courses/{c}/economy/summary", course), ORG))
                    .andExpect(status().isOk());
            mvc.perform(asAdmin(get(API + "/economy/summary"), ORG)).andExpect(status().isOk());

            assertAll(
                    () -> assertEquals(1, audit.lines("COURSE_ECONOMY_QUERY").size()),
                    () -> assertEquals(1, audit.lines("PLATFORM_ECONOMY_QUERY").size()));
        }
    }

    // ---- helpers ---------------------------------------------------------------------------

    private void loseALife(Fixture account) throws Exception {
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));
    }

    private static void assertAmount(String expected, JsonNode actual, String what) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()), what + ": " + actual);
    }

    private void assertOnePhoto(String course) throws Exception {
        JsonNode coins = summary(course).path("coins");
        BigDecimal earned = coins.path("earned").decimalValue();
        BigDecimal spent = coins.path("spent").decimalValue();
        BigDecimal inCirculation = coins.path("in_circulation").decimalValue();
        assertEquals(0, earned.subtract(spent).compareTo(inCirculation),
                "earned " + earned + " - spent " + spent + " must be in_circulation " + inCirculation);
    }

    private JsonNode summary(String course) throws Exception {
        return mapper.readTree(mvc.perform(asProfessor(get(API + "/courses/{c}/economy/summary", course), ORG))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    /** The cohort reports as an assigned professor; the organization one as an administrator (its only role). */
    private MockHttpServletRequestBuilder asProfessorOrAdmin(String route, String course) {
        return route.startsWith("/economy")
                ? asAdmin(get(API + route), ORG)
                : asProfessor(get(API + route, course), ORG);
    }
}
