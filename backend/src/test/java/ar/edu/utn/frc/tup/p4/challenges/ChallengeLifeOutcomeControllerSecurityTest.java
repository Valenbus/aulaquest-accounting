package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Security and wire-format contract tests for {@code ChallengeLifeOutcomeController}
 * behind the real security filter chain and organization context interceptor.
 */
@SpringBootTest(properties = {"app.challenges.life-outcomes.enabled=true"})
class ChallengeLifeOutcomeControllerSecurityTest {

    private static final String COURSE = "11111111-1111-1111-1111-111111111111";
    private static final String STUDENT = "22222222-2222-2222-2222-222222222222";
    private static final String ATTEMPT = "33333333-3333-3333-3333-333333333333";
    private static final String EVENT_ID = "44444444-4444-4444-4444-444444444444";
    private static final String PATH =
            "/api/accounting/courses/" + COURSE + "/accounts/" + STUDENT + "/challenges/" + ATTEMPT + "/life-outcome";
    private static final String ADMIN_ID = "00000000-0000-4000-8000-0000000000c1";
    private static final AccountKey KEY = new AccountKey(STUDENT, COURSE);

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private ChallengeLifeOutcomeService lifeOutcomeService;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                .build();
    }

    @Test
    void serviceWithAccountReadScopeGetsConfirmedZeroInSnakeCase() throws Exception {
        ChallengeLifeOutcomeSnapshot snapshot = new ChallengeLifeOutcomeSnapshot(
                ChallengeLifeSettlementStatus.SETTLED,
                ChallengeClosureType.COMPLETED,
                false,
                1,
                0,
                EVENT_ID,
                EVENT_ID,
                0,
                ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE,
                0,
                0,
                ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE);
        when(lifeOutcomeService.getAttemptLifeOutcome(KEY, ATTEMPT))
                .thenReturn(ChallengeLifeOutcomeResponse.from(STUDENT, COURSE, ATTEMPT, snapshot));

        mvc.perform(asService("MS,accounting.account.read"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.student_id").value(STUDENT))
                .andExpect(jsonPath("$.course_id").value(COURSE))
                .andExpect(jsonPath("$.attempt_id").value(ATTEMPT))
                .andExpect(jsonPath("$.settlement_status").value("SETTLED"))
                .andExpect(jsonPath("$.closure_type").value("COMPLETED"))
                .andExpect(jsonPath("$.reversed").value(false))
                .andExpect(jsonPath("$.outcome_version").value(1))
                .andExpect(jsonPath("$.result_revision").value(0))
                .andExpect(jsonPath("$.correlation_id").value(EVENT_ID))
                .andExpect(jsonPath("$.initial_correlation_id").value(EVENT_ID))
                .andExpect(jsonPath("$.initial_life_delta").value(0))
                .andExpect(jsonPath("$.initial_life_reason").value("NO_LIFE_AT_STAKE"))
                .andExpect(jsonPath("$.last_life_delta").value(0))
                .andExpect(jsonPath("$.net_life_delta").value(0))
                .andExpect(jsonPath("$.life_reason").value("NO_LIFE_AT_STAKE"))
                .andExpect(jsonPath("$.netLifeDelta").doesNotExist())
                .andExpect(jsonPath("$.settlementStatus").doesNotExist())
                .andExpect(jsonPath("$.outcomeVersion").doesNotExist());
    }

    @Test
    void notSettledAndUnknownDistinguishAbsenceOfInformationFromZero() throws Exception {
        when(lifeOutcomeService.getAttemptLifeOutcome(KEY, ATTEMPT))
                .thenReturn(ChallengeLifeOutcomeResponse.from(
                        STUDENT, COURSE, ATTEMPT, ChallengeLifeOutcomeSnapshot.notSettled()));

        mvc.perform(asService("MS,accounting.account.read"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("NOT_SETTLED"))
                .andExpect(jsonPath("$.net_life_delta").value(nullValue()))
                .andExpect(jsonPath("$.life_reason").value(nullValue()))
                .andExpect(jsonPath("$.outcome_version").value(nullValue()));

        when(lifeOutcomeService.getAttemptLifeOutcome(KEY, ATTEMPT))
                .thenReturn(ChallengeLifeOutcomeResponse.from(
                        STUDENT,
                        COURSE,
                        ATTEMPT,
                        ChallengeLifeOutcomeSnapshot.unknown(
                                ChallengeClosureType.COMPLETED, false, 0, EVENT_ID, EVENT_ID)));

        mvc.perform(asService("MS,accounting.account.read"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("UNKNOWN"))
                .andExpect(jsonPath("$.closure_type").value("COMPLETED"))
                .andExpect(jsonPath("$.net_life_delta").value(nullValue()))
                .andExpect(jsonPath("$.life_reason").value(nullValue()))
                .andExpect(jsonPath("$.outcome_version").value(nullValue()));
    }

    @Test
    void administratorAlsoReadsIt() throws Exception {
        when(lifeOutcomeService.getAttemptLifeOutcome(KEY, ATTEMPT))
                .thenReturn(ChallengeLifeOutcomeResponse.from(
                        STUDENT, COURSE, ATTEMPT, ChallengeLifeOutcomeSnapshot.notSettled()));

        mvc.perform(asUser(ADMIN_ID, "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("NOT_SETTLED"));
    }

    @Test
    void missingAccountReturns404() throws Exception {
        when(lifeOutcomeService.getAttemptLifeOutcome(KEY, ATTEMPT))
                .thenThrow(new AccountNotFoundException(STUDENT, COURSE));

        mvc.perform(asService("MS,accounting.account.read"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void serviceWithoutReadScopeOrWithoutOrganizationIsForbidden() throws Exception {
        mvc.perform(asService("MS"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"));
        mvc.perform(asService("MS,accounting.reservation.write"))
                .andExpect(status().isForbidden());
        mvc.perform(get(PATH)
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "challenges-engine")
                        .header("X-Service-Scopes", "MS,accounting.account.read"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(lifeOutcomeService);
    }

    @Test
    void otherUserRolesAndAnonymousAreRejected() throws Exception {
        for (String role : new String[] {"ALUMNO", "PROFESOR", "GESTOR"}) {
            mvc.perform(asUser(ADMIN_ID, role)).andExpect(status().isForbidden());
        }
        mvc.perform(get(PATH))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHENTICATED"));
        verifyNoInteractions(lifeOutcomeService);
    }

    private static MockHttpServletRequestBuilder asUser(String userId, String roles) {
        return get(PATH)
                .header("X-Principal-Type", "user")
                .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-User-Id", userId)
                .header("X-User-Roles", roles);
    }

    private static MockHttpServletRequestBuilder asService(String scopes) {
        return get(PATH)
                .header("X-Principal-Type", "service")
                .header("X-Service-Id", "challenges-engine")
                .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", scopes);
    }
}
