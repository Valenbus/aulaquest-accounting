package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationStatus;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What the read side shows after corrections, end to end (docs/test-plans/09 QRY-02, RNK-05, 07 LIV-32, 06 REV-17
 * and 11 MET-01): a balance a reversal left negative, a ranking flag that comes back, lives above a lowered
 * maximum that still reconcile, an LLM attempt with nothing to reverse, and metrics that never carry an id.
 */
class ReadModelsEndToEndMySqlIntegrationTest extends AbstractAccountingEndToEndTest {

    private static final String ORG = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final Pattern UUID_LIKE =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    @Autowired
    private LivesReconciliationService livesReconciliation;

    @Autowired
    private MeterRegistry registry;

    // QRY-02: coins already spent, and the attempt that earned them is reversed.
    @Test
    void aBalanceLeftNegativeByAReversalIsShownAsItIs() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String earned = UUID.randomUUID().toString();
        String closure = completed(account, earned, "APPROVED", "50.00", null);
        reserve(account, earned, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        buyAndEquipShield(account, ORG, "40.00", 1);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));

        mvc.perform(asStudent(get(API + "/courses/{c}/accounts/me", account.course()), account.student(), ORG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_balance").value(-40.0))
                .andExpect(jsonPath("$.reserved_balance").value(0.0))
                .andExpect(jsonPath("$.available_balance").value(-40.0));
    }

    // RNK-05: the reversal of the only loss gives the student the never-lost flag back in the ranking.
    @Test
    void theRankingGivesTheNeverLostFlagBackWhenTheOnlyLossIsReversed() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String closure = completed(account, attempt, "DISAPPROVE", "0", null);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        ranking(account, 1, false);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));

        ranking(account, 0, true);
    }

    // LIV-32: Courses lowers the maximum below the lives an account holds; that is a valid state.
    @Test
    void livesAboveALoweredMaximumAreKeptAndStillReconcile() throws Exception {
        CohortLivesStub.answer(lifeParameters, 3, 5);
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        dispatch(MARKET_EVENTS, "LIFE_PURCHASE_CONFIRMED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "quantity": 2}
                """.formatted(account.student(), account.course(), UUID.randomUUID()));
        assertEquals(5, intColumn(account, "current_lives"));

        CohortLivesStub.answer(lifeParameters, 3, 3);

        assertEquals(LivesReconciliationStatus.CONSISTENT, livesReconciliation.reconcileAccount(account.id()).status());
        mvc.perform(asStudent(get(API + "/courses/{c}/accounts/me", account.course()), account.student(), ORG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current_lives").value(5))
                .andExpect(jsonPath("$.max_lives").value(3));
    }

    // REV-17: an approved LLM never credits coins, and without a hold nor items there is nothing to reverse.
    @Test
    void anApprovedLlmAttemptWithoutHoldNorItemsHasNothingToReverse() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        String closure = completedLlm(account, attempt, "APPROVED", "40.00", null);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));

        assertEquals("NOTHING_TO_REVERSE", outboxPayload(account, "LIQUIDATION_REVERSAL_REJECTED")
                .path("reason").asText());
        assertBalance(account, "0.00");
    }

    // MET-01: after a journey through every flow, no metric of Accounting carries an identifier as a tag.
    @Test
    void noMetricOfAccountingCarriesAnIdentifierAfterEveryFlowRan() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String earned = UUID.randomUUID().toString();
        reserve(account, earned, false).andExpect(status().isCreated());
        String closure = completed(account, earned, "APPROVED", "50.00", null);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        UUID shield = buyAndEquipShield(account, ORG, "10.00", 1);
        String lost = UUID.randomUUID().toString();
        reserve(account, lost).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, lost, "DISAPPROVE", "0", shield));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, earned, 2, "DISAPPROVE", "0"));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));
        // Every flow of the journey really ran: a rejection would leave its own metrics, not these.
        assertTrue(outboxEventTypes(account).keySet().containsAll(List.of("LIQUIDATION_APPLIED",
                "LIQUIDATION_ADJUSTED", "LIQUIDATION_REVERSED", "HOLD_CONFIRMED", "ITEM_CREDITED")),
                "events of the journey: " + outboxEventTypes(account));
        mvc.perform(asStudent(get(API + "/courses/{c}/accounts/me/coins-movements", account.course()),
                account.student(), ORG)).andExpect(status().isOk());
        mvc.perform(asProfessor(get(API + "/courses/{c}/economy/summary", account.course()), ORG))
                .andExpect(status().isOk());

        List<String> leaks = new ArrayList<>();
        int checked = 0;
        for (Meter meter : registry.getMeters()) {
            if (!meter.getId().getName().startsWith("accounting.")) {
                continue;
            }
            checked++;
            for (Tag tag : meter.getId().getTags()) {
                if (UUID_LIKE.matcher(tag.getValue()).find()) {
                    leaks.add(meter.getId().getName() + " " + tag.getKey() + "=" + tag.getValue());
                }
            }
        }
        assertTrue(checked > 0, "the journey registered metrics of Accounting");
        assertTrue(leaks.isEmpty(), "metrics with an identifier as a tag: " + leaks);
    }

    private void ranking(Fixture account, int livesLost, boolean neverLost) throws Exception {
        mvc.perform(asReadingService(get(API + "/courses/{c}/accounts", account.course()), ORG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].student_id").value(account.student()))
                .andExpect(jsonPath("$.content[0].total_lives_lost").value(livesLost))
                .andExpect(jsonPath("$.content[0].never_lost_a_life").value(neverLost));
    }
}
