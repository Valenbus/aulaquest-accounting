package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.configs.TraceCorrelationFilter;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.Filter;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The read routes with the real security chain and the real database (docs/test-plans/02 SEC-01, 03, 04, 06, 08,
 * 17; 07 LIV-21, 23, 24, 33; 09 QRY-01, 03, 04, 05, RNK-02, 03, CNH-01, 03). Courses is the double of the base:
 * what it answers for a membership is covered by {@code GatewayCourseAuthorizationAdapterTest}; here it is what
 * each route does with that answer.
 * <p>RNK-02 pages over few accounts with a small size: the paging is the same for 1201 accounts and 500 per page.
 * CNH-01 lists every debit and adjustment that has a real flow; the debit reversal has no channel (the direct
 * request is off), so it is the reversal of a credit that appears in the history.
 */
class AccountQueriesEndToEndMySqlIntegrationTest extends AbstractAccountingEndToEndTest {

    private static final String ORG = TestOrganizations.TEST_ORGANIZATION_ID;
    @Autowired
    private WebApplicationContext context;

    // SEC-01
    @Test
    void meIsAlwaysTheAccountOfTheCallerWhateverTheRequestSays() throws Exception {
        String course = UUID.randomUUID().toString();
        Fixture mine = enroll(ORG, UUID.randomUUID().toString(), course);
        Fixture other = enroll(ORG, UUID.randomUUID().toString(), course);
        credit(other, "70.00");

        mvc.perform(asStudent(get(API + "/courses/{c}/accounts/me", course), mine.student(), ORG)
                        .param("studentId", other.student()).param("student_id", other.student()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_balance").value(0.0));
    }

    // SEC-03 and SEC-04: what the route does with the answer of Courses.
    @Test
    void aProfessorReadsAnAccountOnlyWhenCoursesConfirmsTheCohort() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String route = API + "/courses/{c}/accounts/{s}";

        mvc.perform(asProfessor(get(route, account.course(), account.student()), ORG)).andExpect(status().isOk());

        when(courses.hasAccess(any(), anyString(), any())).thenReturn(false);
        mvc.perform(asProfessor(get(route, account.course(), account.student()), ORG))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"));
    }

    // SEC-06
    @Test
    void aGestorOnlyReadsTheAccountAndTheEconomy() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String base = API + "/courses/{c}/accounts/{s}";

        mvc.perform(asGestor(get(base, account.course(), account.student()))).andExpect(status().isOk());
        mvc.perform(asGestor(get(API + "/courses/{c}/economy/summary", account.course()))).andExpect(status().isOk());
        for (String route : List.of("/coins-movements", "/lives-movements", "/coin-holds", "/items", "/items-history",
                "/audit-trail", "/lives-availability")) {
            mvc.perform(asGestor(get(base + route, account.course(), account.student())))
                    .andExpect(status().isForbidden());
        }
    }

    // SEC-08: an answer of Courses that cannot be used is the same failure as no answer (the adapter's rule).
    @Test
    void coursesDownWhileAuthorizingIsServiceUnavailable() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        when(courses.hasAccess(any(), anyString(), any())).thenThrow(
                new AccountAccessDeniedException(AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE));

        mvc.perform(asProfessor(get(API + "/courses/{c}/accounts/{s}", account.course(), account.student()), ORG))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("DEPENDENCY_UNAVAILABLE"));
    }

    // SEC-17: every error has the shape of the common contract.
    @Test
    void everyErrorIsAProblemJsonWithTheFieldsOfTheContract() throws Exception {
        // With the filter that reads X-Request-Id, which the MockMvc of the base does not register.
        MockMvc traced = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(TraceCorrelationFilter.class),
                        context.getBean("springSecurityFilterChain", Filter.class)).build();
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String me = API + "/courses/{c}/accounts/me";
        assertProblem(traced.perform(asStudent(get(me + "/coins-movements", account.course()), account.student(), ORG)
                .param("size", "101").header("X-Request-Id", "req-400")), 400, "req-400");
        assertProblem(traced.perform(get(me, account.course()).header("X-Request-Id", "req-401")), 401, "req-401");
        assertProblem(traced.perform(asStudent(get(API + "/courses/{c}/accounts/{s}", account.course(),
                account.student()), account.student(), ORG).header("X-Request-Id", "req-403")), 403, "req-403");
        assertProblem(traced.perform(asAdmin(get(API + "/courses/{c}/accounts/{s}", account.course(),
                UUID.randomUUID()), ORG).header("X-Request-Id", "req-404")), 404, "req-404");
        unenroll(ORG, account);
        assertProblem(traced.perform(asStudent(get(me, account.course()), account.student(), ORG)
                .header("X-Request-Id", "req-409")), 409, "req-409");

        // A failure outside the authorization, which fails closed with a 503 instead.
        Fixture active = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        when(lifeParameters.forCohort(anyString())).thenThrow(new IllegalStateException("a secret detail"));
        String body = assertProblem(traced.perform(asStudent(get(me, active.course()), active.student(), ORG)
                .header("X-Request-Id", "req-500")), 500, "req-500");
        assertFalse(body.contains("a secret detail"), "a 500 never shows the detail: " + body);
    }

    // QRY-01
    @Test
    void theStateOfAnAccountAddsUpItsReservationsAndTheMaximumOfTheCohort() throws Exception {
        CohortLivesStub.answer(lifeParameters, 3, 5);
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        credit(account, "100.00");
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account,
                holdCreate(account, UUID.randomUUID().toString(), "30.00"));
        reserve(account, UUID.randomUUID().toString()).andExpect(status().isCreated());

        mvc.perform(asStudent(get(API + "/courses/{c}/accounts/me", account.course()), account.student(), ORG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_balance").value(100.0))
                .andExpect(jsonPath("$.reserved_balance").value(30.0))
                .andExpect(jsonPath("$.available_balance").value(70.0))
                .andExpect(jsonPath("$.current_lives").value(3))
                .andExpect(jsonPath("$.reserved_lives").value(1))
                .andExpect(jsonPath("$.max_lives").value(5));
    }

    // QRY-03 and QRY-04
    @Test
    void aMissingAccountAndAnInactiveOneAnswerWhatEachCallerNeeds() throws Exception {
        String course = UUID.randomUUID().toString();
        mvc.perform(asStudent(get(API + "/courses/{c}/accounts/me", course), UUID.randomUUID().toString(), ORG))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_PROVISIONING"));
        mvc.perform(asAdmin(get(API + "/courses/{c}/accounts/{s}", course, UUID.randomUUID()), ORG))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));

        Fixture account = enroll(ORG, UUID.randomUUID().toString(), course);
        unenroll(ORG, account);
        mvc.perform(asStudent(get(API + "/courses/{c}/accounts/me", course), account.student(), ORG))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ACCOUNT_INACTIVE"));
    }

    // QRY-05 and LIV-21: the state needs the maximum of Courses; the gate of Roadmap never asks for it.
    @Test
    void coursesDownBreaksTheStateButNeverTheLivesAvailability() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        when(lifeParameters.forCohort(anyString())).thenThrow(new LifeParametersUnavailableException());

        mvc.perform(asStudent(get(API + "/courses/{c}/accounts/me", account.course()), account.student(), ORG))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_LIFE_PARAMETERS_UNAVAILABLE"));
        mvc.perform(asReadingService(get(API + "/courses/{c}/accounts/{s}/lives-availability", account.course(),
                        account.student()), ORG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current_lives").value(INITIAL_LIVES))
                .andExpect(jsonPath("$.reserved_lives").value(0))
                .andExpect(jsonPath("$.max_lives").doesNotExist());
    }

    // RNK-02 and RNK-03
    @Test
    void theRankingPagesWithoutRepeatingNorLosingAnyoneAndRejectsABadSize() throws Exception {
        String course = UUID.randomUUID().toString();
        Set<String> enrolled = new HashSet<>();
        for (int index = 0; index < 5; index++) {
            enrolled.add(enroll(ORG, UUID.randomUUID().toString(), course).student());
        }
        Set<String> seen = new HashSet<>();
        boolean[] hasNext = {true, true, false};
        for (int page = 0; page < hasNext.length; page++) {
            JsonNode body = json(asReadingService(get(API + "/courses/{c}/accounts", course), ORG)
                    .param("page", String.valueOf(page)).param("size", "2"));
            assertEquals(hasNext[page], body.path("has_next").asBoolean(), "has_next of page " + page);
            body.path("content").forEach(row -> assertTrue(seen.add(row.path("student_id").asText()), "repeated"));
        }
        assertEquals(enrolled, seen);

        for (String size : List.of("0", "1001")) {
            mvc.perform(asReadingService(get(API + "/courses/{c}/accounts", course), ORG).param("size", size))
                    .andExpect(status().isBadRequest());
        }
    }

    // CNH-01
    @Test
    void theCoinsHistoryShowsEveryMovementTypeWithItsSign() throws Exception {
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

        JsonNode movements = json(asStudent(get(API + "/courses/{c}/accounts/me/coins-movements", account.course()),
                account.student(), ORG).param("size", "100")).path("content");

        assertEquals(1, signOf(movements, "DIRECT_PURCHASE_DEBIT", -1));
        assertEquals(1, signOf(movements, "AUCTION_WIN_DEBIT", -1));
        assertEquals(1, signOf(movements, "COLLECTIVE_PURCHASE_DEBIT", -1));
        assertEquals(1, signOf(movements, "COLLECTIVE_FORFEIT_DEBIT", -1));
        assertEquals(1, signOf(movements, "CHALLENGE_ADJUSTMENT_DEBIT", -1));
        assertEquals(1, signOf(movements, "CHALLENGE_ADJUSTMENT_CREDIT", 1));
        assertEquals(1, signOf(movements, "COINS_REVERSAL", -1));
        assertEquals(3, signOf(movements, "CHALLENGE_CREDIT", 1));
    }

    // CNH-03
    @Test
    void theCoinsHistoryOfACohortNeverShowsAnotherCohortOfTheSameStudent() throws Exception {
        String student = UUID.randomUUID().toString();
        Fixture here = enroll(ORG, student, UUID.randomUUID().toString());
        Fixture there = enroll(ORG, student, UUID.randomUUID().toString());
        credit(here, "10.00");
        credit(there, "20.00");

        JsonNode movements = json(asStudent(get(API + "/courses/{c}/accounts/me/coins-movements", here.course()),
                student, ORG)).path("content");

        assertEquals(1, movements.size());
        assertEquals(0, movements.get(0).path("amount").decimalValue().compareTo(new BigDecimal("10.00")));
    }

    // LIV-23: every kind of lives movement, newest first, paged without repeating.
    @Test
    void theLivesHistoryShowsEveryKindOfMovementInAFixedOrderAndPages() throws Exception {
        CohortLivesStub.answer(lifeParameters, 3, 5);
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String lost = UUID.randomUUID().toString();
        reserve(account, lost).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, lost, "DISAPPROVE", "0", null));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, lost, 2, "APPROVED", "0"));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, lost, 3, "DISAPPROVE", "0"));
        String recovered = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, recovered, "APPROVED"));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, recovered, 2, "DISAPPROVE", "0"));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, recovered, 3, "APPROVED", "0"));
        dispatch(MARKET_EVENTS, "LIFE_PURCHASE_CONFIRMED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "quantity": 1}
                """.formatted(account.student(), account.course(), UUID.randomUUID()));
        String route = API + "/courses/{c}/accounts/me/lives-movements";

        JsonNode all = json(asStudent(get(route, account.course()), account.student(), ORG).param("size", "100"))
                .path("content");

        Set<String> types = new HashSet<>();
        List<String> dates = new ArrayList<>();
        for (JsonNode movement : all) {
            types.add(movement.path("movement_type").asText());
            dates.add(movement.path("created_datetime").asText());
        }
        assertTrue(types.containsAll(Set.of("INITIAL_CREDIT", "CHALLENGE_DEDUCT", "CHALLENGE_LOSS_ADJUSTMENT_CREDIT",
                "CHALLENGE_LOSS_ADJUSTMENT_DEBIT", "CHALLENGE_RECOVERY_CREDIT", "CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT",
                "CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT", "LIFE_PURCHASE_CREDIT")), types.toString());
        List<String> newestFirst = new ArrayList<>(dates);
        newestFirst.sort(Comparator.reverseOrder());
        assertEquals(newestFirst, dates, "newest first");
        Set<String> paged = new HashSet<>();
        for (int page = 0; page * 3 < all.size(); page++) {
            json(asStudent(get(route, account.course()), account.student(), ORG).param("size", "3")
                    .param("page", String.valueOf(page))).path("content")
                    .forEach(row -> assertTrue(paged.add(row.path("id").asText(row.toString())), "repeated " + row));
        }
        assertEquals(all.size(), paged.size());
    }

    // LIV-24 and LIV-33
    @Test
    void theLivesHistoryOfNobodyIsNotYetProvisionedAndTheReconciliationValidatesItsBatch() throws Exception {
        String course = UUID.randomUUID().toString();
        // Like GET /me: without an account the history is the provisioning 404, never an empty page.
        mvc.perform(asStudent(get(API + "/courses/{c}/accounts/me/lives-movements", course),
                        UUID.randomUUID().toString(), ORG))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_PROVISIONING"));
        for (String batch : List.of("0", "501")) {
            mvc.perform(asAdmin(get(API + "/courses/{c}/lives-reconciliation", course), ORG).param("batchSize", batch))
                    .andExpect(status().isBadRequest());
        }
    }

    // ---- helpers ---------------------------------------------------------------------------

    private String assertProblem(ResultActions result, int code, String requestId) throws Exception {
        return result.andExpect(status().is(code))
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").isNotEmpty())
                .andExpect(jsonPath("$.detail").isNotEmpty())
                .andExpect(jsonPath("$.instance", containsString("/api/accounting")))
                .andExpect(jsonPath("$.code").isNotEmpty())
                .andExpect(jsonPath("$.request_id").value(requestId))
                .andReturn().getResponse().getContentAsString();
    }

    private static MockHttpServletRequestBuilder asGestor(MockHttpServletRequestBuilder request) {
        return request.header("X-Principal-Type", "user").header("X-User-Id", UUID.randomUUID().toString())
                .header("X-User-Roles", "GESTOR").header("X-Organization-Id", ORG);
    }

    private JsonNode json(MockHttpServletRequestBuilder request) throws Exception {
        return mapper.readTree(mvc.perform(request).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    /** How many movements of that type there are, failing if one has the wrong sign. */
    private static int signOf(JsonNode movements, String type, int sign) {
        int found = 0;
        for (JsonNode movement : movements) {
            if (type.equals(movement.path("movement_type").asText())) {
                assertEquals(sign, movement.path("amount").decimalValue().signum(), type);
                found++;
            }
        }
        return found;
    }
}
