package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AccountNow;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptEffect;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeEconomicOutcomeResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.CoinsEffect;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EffectStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ItemEffectEntry;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ItemsEffect;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LivesEffect;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeEconomicOutcomeService;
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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Security and wire-format tests of {@code ChallengeEconomicOutcomeController}
 * behind the real security filter chain and organization interceptor.
 */
@SpringBootTest(properties = {"app.challenges.life-outcomes.enabled=true"})
class ChallengeEconomicOutcomeControllerSecurityTest {

    private static final String COURSE = "11111111-1111-1111-1111-111111111111";
    private static final String STUDENT = "22222222-2222-2222-2222-222222222222";
    private static final String ATTEMPT = "33333333-3333-3333-3333-333333333333";
    private static final String EVENT_ID = "44444444-4444-4444-4444-444444444444";
    private static final String ITEM_ID = "55555555-5555-5555-5555-555555555555";
    private static final String PATH = "/api/accounting/courses/" + COURSE + "/accounts/" + STUDENT
            + "/challenges/" + ATTEMPT + "/economic-outcome";
    private static final String ADMIN_ID = "00000000-0000-4000-8000-0000000000c1";
    private static final String SCOPE = "MS,accounting.account.read";
    private static final AccountKey KEY = new AccountKey(STUDENT, COURSE);

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private ChallengeEconomicOutcomeService economicOutcomeService;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                .build();
    }

    @Test
    void serviceWithAccountReadScopeGetsTheOutcomeInSnakeCase() throws Exception {
        when(economicOutcomeService.getAttemptEconomicOutcome(KEY, ATTEMPT)).thenReturn(settled());

        mvc.perform(asService(SCOPE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.student_id").value(STUDENT))
                .andExpect(jsonPath("$.settlement_status").value("SETTLED"))
                .andExpect(jsonPath("$.closure_type").value("COMPLETED"))
                .andExpect(jsonPath("$.reversed").value(false))
                .andExpect(jsonPath("$.outcome_version").value(1))
                .andExpect(jsonPath("$.result_revision").value(0))
                .andExpect(jsonPath("$.correlation_id").value(EVENT_ID))
                .andExpect(jsonPath("$.initial_correlation_id").value(EVENT_ID))
                .andExpect(jsonPath("$.attempt_effect.lives.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.attempt_effect.lives.net_life_delta").value(-1))
                .andExpect(jsonPath("$.attempt_effect.lives.life_reason").value("LIFE_DEDUCTED"))
                .andExpect(jsonPath("$.attempt_effect.lives.initial_life_delta").value(-1))
                .andExpect(jsonPath("$.attempt_effect.lives.initial_life_reason").value("LIFE_DEDUCTED"))
                .andExpect(jsonPath("$.attempt_effect.lives.last_life_delta").value(-1))
                .andExpect(jsonPath("$.attempt_effect.coins.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.attempt_effect.coins.net_amount").value(12.5))
                .andExpect(jsonPath("$.attempt_effect.items.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].sequence").value(1))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].occurred_at")
                        .value("2026-11-12T19:00:00Z"))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].item_instance_id").value(ITEM_ID))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].transition_type").value("RESOLVED"))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].charge_spent").value(true))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].remaining_uses_after").value(1))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].result_revision").value(nullValue()))
                .andExpect(jsonPath("$.account_now.observed_at").value("2026-11-12T20:00:00Z"))
                .andExpect(jsonPath("$.account_now.current_lives").value(2))
                .andExpect(jsonPath("$.account_now.max_lives").value(3))
                .andExpect(jsonPath("$.account_now.total_balance").value(120.0))
                .andExpect(jsonPath("$.attemptEffect").doesNotExist())
                .andExpect(jsonPath("$.accountNow").doesNotExist());
    }

    @Test
    void pendingAndUnknownBlocksCarryNullValuesNeverZero() throws Exception {
        when(economicOutcomeService.getAttemptEconomicOutcome(KEY, ATTEMPT)).thenReturn(blocks(
                ChallengeLifeSettlementStatus.NOT_SETTLED, EffectStatus.PENDING));

        mvc.perform(asService(SCOPE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("NOT_SETTLED"))
                .andExpect(jsonPath("$.attempt_effect.lives.status").value("PENDING"))
                .andExpect(jsonPath("$.attempt_effect.lives.net_life_delta").value(nullValue()))
                .andExpect(jsonPath("$.attempt_effect.coins.status").value("PENDING"))
                .andExpect(jsonPath("$.attempt_effect.coins.net_amount").value(nullValue()))
                .andExpect(jsonPath("$.attempt_effect.items.status").value("PENDING"))
                .andExpect(jsonPath("$.attempt_effect.items.entries").value(nullValue()))
                .andExpect(jsonPath("$.account_now.max_lives").value(nullValue()));

        when(economicOutcomeService.getAttemptEconomicOutcome(KEY, ATTEMPT)).thenReturn(blocks(
                ChallengeLifeSettlementStatus.UNKNOWN, EffectStatus.UNKNOWN));

        mvc.perform(asService(SCOPE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("UNKNOWN"))
                .andExpect(jsonPath("$.attempt_effect.coins.status").value("UNKNOWN"))
                .andExpect(jsonPath("$.attempt_effect.coins.net_amount").value(nullValue()))
                .andExpect(jsonPath("$.attempt_effect.items.entries").value(nullValue()));
    }

    @Test
    void administratorAlsoReadsIt() throws Exception {
        when(economicOutcomeService.getAttemptEconomicOutcome(KEY, ATTEMPT)).thenReturn(settled());

        mvc.perform(asUser(ADMIN_ID, "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("SETTLED"));
    }

    @Test
    void missingAccountOrOtherOrganizationAccountReturns404() throws Exception {
        when(economicOutcomeService.getAttemptEconomicOutcome(KEY, ATTEMPT))
                .thenThrow(new AccountNotFoundException(STUDENT, COURSE));

        mvc.perform(asService(SCOPE))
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
                        .header("X-Service-Scopes", SCOPE))
                .andExpect(status().isForbidden());
        verifyNoInteractions(economicOutcomeService);
    }

    @Test
    void otherUserRolesAndAnonymousAreRejected() throws Exception {
        for (String role : new String[] {"ALUMNO", "PROFESOR", "GESTOR"}) {
            mvc.perform(asUser(ADMIN_ID, role)).andExpect(status().isForbidden());
        }
        mvc.perform(get(PATH))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHENTICATED"));
        verifyNoInteractions(economicOutcomeService);
    }

    private static ChallengeEconomicOutcomeResponse settled() {
        ItemEffectEntry entry = new ItemEffectEntry(1, Instant.parse("2026-11-12T19:00:00Z"), ITEM_ID, "Shield",
                "SHIELD", "ABSORB_FAILURE", 1, "gold", "RESOLVED", true, 1, 2, null);
        return new ChallengeEconomicOutcomeResponse(STUDENT, COURSE, ATTEMPT, ChallengeLifeSettlementStatus.SETTLED,
                ChallengeClosureType.COMPLETED, false, 1, 0, EVENT_ID, EVENT_ID,
                new AttemptEffect(
                        new LivesEffect(EffectStatus.CONFIRMED, -1, ChallengeLifeOutcomeReason.LIFE_DEDUCTED, -1,
                                ChallengeLifeOutcomeReason.LIFE_DEDUCTED, -1),
                        new CoinsEffect(EffectStatus.CONFIRMED, new BigDecimal("12.50")),
                        new ItemsEffect(EffectStatus.CONFIRMED, List.of(entry))),
                new AccountNow(Instant.parse("2026-11-12T20:00:00Z"), 2, 0, 3, new BigDecimal("120.00")));
    }

    private static ChallengeEconomicOutcomeResponse blocks(ChallengeLifeSettlementStatus status,
                                                           EffectStatus effect) {
        return new ChallengeEconomicOutcomeResponse(STUDENT, COURSE, ATTEMPT, status, null, false, null, null,
                null, null,
                new AttemptEffect(LivesEffect.without(effect), new CoinsEffect(effect, null),
                        new ItemsEffect(effect, null)),
                new AccountNow(Instant.parse("2026-11-12T20:00:00Z"), 2, 0, null, new BigDecimal("120.00")));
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
