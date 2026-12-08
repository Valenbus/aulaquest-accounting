package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What a change of verdict does to the life and the shield of a settled attempt
 * (CHALLENGE_RESULT_RECTIFIED) against the real database: the counters, the lives ledger, the charges
 * of the shield, the registry of revisions and the answers to Motor must agree at every step, also when
 * the same attempt flips several times, and the reversal afterwards gives back the net. The coins have
 * their own scenarios in ChallengeRectificationMySqlIntegrationTest.
 */
@TestPropertySource(properties = "app.challenges.rectification.enabled=true")
class ChallengeRectificationLivesMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String PROFESSOR_ID = "5d2d7f3a-1f0e-4b53-9d0b-2f6a1d8b7c11";
    private static final String TYPE = "CHALLENGE_RESULT_RECTIFIED";

    @Autowired
    private LivesLedgerRepository livesLedger;

    @Autowired
    private ChallengeReservationService reservationService;

    /** The reversals and the registry point at the account: the fixture deletes them first. */
    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM coins_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", id);
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", id);
        jdbcTemplate.update("DELETE FROM challenge_result_revisions WHERE account_id = ?", id);
        super.deleteDomainData(accountId);
    }

    // ---- a life at stake -------------------------------------------------------------------

    @Test
    void theLifeIsLostAndGivenBackWithEachChangeOfVerdictAndTheCountersAgreeEveryTime() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00", null);
        assertLives(account, 3, 0);

        Map<String, Integer> beforeDown = outboxEventTypes(account);
        rectify(account, attempt, 2, "DISAPPROVE", "0");
        assertAll(
                () -> assertLives(account, 2, 1),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_LOSS_ADJUSTMENT_DEBIT")),
                () -> assertEquals(-1, lastLivesQuantity(account)),
                () -> assertBalance(account, "0.00"),
                () -> assertTrue(revisionFlag(account, attempt, 2, "life_lost")),
                () -> assertFalse(revisionFlag(account, attempt, 2, "shield_spent")),
                () -> assertPublished(account, beforeDown,
                        Map.of("BALANCE_DEBITED", 1, "LIFE_DEBITED", 1, "LIQUIDATION_ADJUSTED", 1)));
        JsonNode down = lastAdjusted(account);
        assertEquals(-1, down.get("life_delta").asInt());
        assertFalse(down.has("charges_delta"), "nothing about the items goes to Motor");

        Map<String, Integer> beforeUp = outboxEventTypes(account);
        rectify(account, attempt, 3, "APPROVED", "50.00");
        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_LOSS_ADJUSTMENT_CREDIT")),
                () -> assertEquals(1, lastLivesQuantity(account)),
                () -> assertBalance(account, "50.00"),
                () -> assertFalse(revisionFlag(account, attempt, 3, "life_lost")),
                () -> assertPublished(account, beforeUp,
                        Map.of("BALANCE_CREDITED", 1, "LIFE_CREDITED", 1, "LIQUIDATION_ADJUSTED", 1)));
        assertEquals(1, lastAdjusted(account).get("life_delta").asInt());

        // The same attempt flips again: the registry and the indexes admit the repetition.
        rectify(account, attempt, 4, "DISAPPROVE", "0");
        assertLives(account, 2, 1);
        rectify(account, attempt, 5, "APPROVED", "50.00");
        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(2, ledgerCount("lives_ledgers", account, "CHALLENGE_LOSS_ADJUSTMENT_DEBIT")),
                () -> assertEquals(2, ledgerCount("lives_ledgers", account, "CHALLENGE_LOSS_ADJUSTMENT_CREDIT")),
                () -> assertEquals(4, revisionRows(account, attempt)),
                () -> assertEquals(List.of(), rejections(account)));
    }

    @Test
    void aLifeLostAtTheClosureComesBackAndAtTheMaximumTheEntryIsZeroButItIsPublished() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "DISAPPROVE", "0", null);
        assertLives(account, 2, 1);
        // The student bought a life meanwhile: the account is at the maximum.
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = 3 WHERE id = ?", account.id().toString());
        Map<String, Integer> before = outboxEventTypes(account);

        rectify(account, attempt, 2, "APPROVED", "30.00");

        assertAll(
                () -> assertEquals(3, intColumn(account, "current_lives"), "never above the maximum"),
                () -> assertEquals(0, intColumn(account, "total_lives_lost"), "the loss is forgotten anyway"),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_LOSS_ADJUSTMENT_CREDIT")),
                () -> assertEquals(0, lastLivesQuantity(account)),
                () -> assertEquals(0L, livesLedger.sumNetLivesLost(account.id())),
                () -> assertPublished(account, before,
                        Map.of("BALANCE_CREDITED", 1, "LIFE_CREDITED", 1, "LIQUIDATION_ADJUSTED", 1)));
        assertEquals(0, lastAdjusted(account).get("life_delta").asInt());
        assertEquals(0, outboxPayloadOf(account, "LIFE_CREDITED").get("lives_awarded").asInt());
    }

    @Test
    void anAccountWithoutLivesStillCountsTheLossForTheRanking() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00", null);
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = 0 WHERE id = ?", account.id().toString());

        rectify(account, attempt, 2, "DISAPPROVE", "0");

        // The fixture wrote current_lives straight on the row, so the entries are not compared with it here.
        assertAll(
                () -> assertEquals(0, intColumn(account, "current_lives")),
                () -> assertEquals(1, intColumn(account, "total_lives_lost")),
                () -> assertEquals(0, lastLivesQuantity(account), "nothing to take, but the loss counts"),
                () -> assertEquals(1L, livesLedger.sumNetLivesLost(account.id())));
    }

    @Test
    void aLossThatTookNothingGivesNothingBackAndTheCycleDoesNotMintALife() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00", null);
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = 0 WHERE id = ?", account.id().toString());

        rectify(account, attempt, 2, "DISAPPROVE", "0");
        rectify(account, attempt, 3, "APPROVED", "50.00");

        // The fixture wrote current_lives straight on the row, so the entries are not compared with it here.
        assertAll(
                () -> assertEquals(0, intColumn(account, "current_lives"), "no life out of thin air"),
                () -> assertEquals(0, intColumn(account, "total_lives_lost"), "the loss is forgotten"),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_LOSS_ADJUSTMENT_DEBIT")),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_LOSS_ADJUSTMENT_CREDIT")),
                () -> assertEquals(0, lastLivesQuantity(account), "the credit gives back what the debit took"),
                () -> assertEquals(0L, livesLedger.sumNetLivesLost(account.id())));
        assertEquals(0, lastAdjusted(account).get("life_delta").asInt());
    }

    @Test
    void anAttemptWithoutALifeAtStakeMovesNoLife() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        rectify(account, attempt, 2, "DISAPPROVE", "0");

        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(0, ledgerRows("lives_ledgers", account)),
                () -> assertBalance(account, "0.00"));
    }

    // The attempt started with no life at stake (no hold): the rectification moves no life
    // and says so, as the closure did.
    @Test
    void anAttemptThatStakedNoLifeRectifiesWithNoLifeAtStake() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID attempt = UUID.randomUUID();
        reservationService.createChallengeReservation(account.student(), account.course(), attempt.toString(),
                "PRACTICAL", false, ItemSelectionFilter.none(), false);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt.toString(), "DISAPPROVE", "0", null));

        rectify(account, attempt.toString(), 2, "APPROVED", "50.00");

        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(0, ledgerRows("lives_ledgers", account)),
                () -> assertEquals("NO_LIFE_AT_STAKE", lastAdjusted(account).get("life_reason").asText()));
    }

    // ---- the shield -------------------------------------------------------------------------

    @Test
    void aShieldSavesTheLifeAndItsChargeComesAndGoesWithEachRevision() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, TWO_CHARGE_ITEM, SHIELD, ABSORB_FAILURE);
        String attempt = settle(account, "APPROVED", "50.00", shield);
        assertAll(
                () -> assertEquals("EQUIPPED", itemStatus(shield), "approved: the shield is kept"),
                () -> assertEquals(2, remainingUses(shield)));

        Map<String, Integer> beforeDown = outboxEventTypes(account);
        rectify(account, attempt, 2, "DISAPPROVE", "0");
        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(0, ledgerRows("lives_ledgers", account), "the shield saves the life"),
                () -> assertEquals(1, remainingUses(shield)),
                () -> assertEquals("EQUIPPED", itemStatus(shield)),
                () -> assertEquals(1, transitionRows(shield, "RECTIFICATION_SPENT")),
                () -> assertTrue(revisionFlag(account, attempt, 2, "shield_spent")),
                () -> assertFalse(revisionFlag(account, attempt, 2, "life_lost")),
                () -> assertChargesReconcile(shield),
                () -> assertPublished(account, beforeDown, Map.of("BALANCE_DEBITED", 1, "LIQUIDATION_ADJUSTED", 1)));
        JsonNode down = lastAdjusted(account);
        assertEquals(0, down.get("life_delta").asInt());
        assertFalse(down.has("charges_delta"));

        rectify(account, attempt, 3, "APPROVED", "50.00");
        assertAll(
                () -> assertEquals(2, remainingUses(shield)),
                () -> assertEquals(1, transitionRows(shield, "RECTIFICATION_RESTORED")),
                () -> assertFalse(revisionFlag(account, attempt, 3, "shield_spent")),
                () -> assertChargesReconcile(shield));

        rectify(account, attempt, 4, "DISAPPROVE", "0");
        rectify(account, attempt, 5, "APPROVED", "50.00");
        assertAll(
                () -> assertEquals(2, remainingUses(shield)),
                () -> assertEquals(2, transitionRows(shield, "RECTIFICATION_SPENT")),
                () -> assertEquals(2, transitionRows(shield, "RECTIFICATION_RESTORED")),
                () -> assertEquals(0, transitionRows(shield, "CHARGE_RESTORED"), "a rectification is no reversal"),
                () -> assertChargesReconcile(shield),
                () -> assertLives(account, 3, 0),
                () -> assertEquals(List.of(), rejections(account)));
    }

    @Test
    void aShieldChargeSpentAtTheClosureComesBackWhenTheVerdictBecomesApproved() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, TWO_CHARGE_ITEM, SHIELD, ABSORB_FAILURE);
        String attempt = settle(account, "DISAPPROVE", "0", shield);
        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(1, remainingUses(shield), "the closure spent a charge"));

        rectify(account, attempt, 2, "APPROVED", "30.00");
        assertAll(
                () -> assertEquals(2, remainingUses(shield)),
                () -> assertEquals(1, transitionRows(shield, "RECTIFICATION_RESTORED")),
                () -> assertLives(account, 3, 0),
                () -> assertChargesReconcile(shield));

        rectify(account, attempt, 3, "DISAPPROVE", "0");
        assertAll(
                () -> assertEquals(1, remainingUses(shield)),
                () -> assertLives(account, 3, 0),
                () -> assertChargesReconcile(shield));
    }

    @Test
    void aLastChargeConsumesTheShieldAndAnotherRevisionGivesItBack() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SINGLE_CHARGE_ITEM, SHIELD, ABSORB_FAILURE);
        String attempt = settle(account, "APPROVED", "50.00", shield);

        rectify(account, attempt, 2, "DISAPPROVE", "0");
        assertAll(
                () -> assertEquals("CONSUMED", itemStatus(shield)),
                () -> assertEquals(0, remainingUses(shield)),
                () -> assertChargesReconcile(shield));

        rectify(account, attempt, 3, "APPROVED", "50.00");
        assertAll(
                () -> assertEquals("AVAILABLE", itemStatus(shield)),
                () -> assertEquals(1, remainingUses(shield)),
                () -> assertChargesReconcile(shield));
    }

    @Test
    void aShieldReservedByTheNextAttemptSavesTheLifeAndGoesOnReserved() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, TWO_CHARGE_ITEM, SHIELD, ABSORB_FAILURE);
        String attempt = settle(account, "APPROVED", "50.00", shield);
        String next = UUID.randomUUID().toString();
        reserve(account, next).andExpect(status().isCreated());

        rectify(account, attempt, 2, "DISAPPROVE", "0");
        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals("RESERVED", itemStatus(shield)),
                () -> assertEquals(1, remainingUses(shield)),
                () -> assertTrue(revisionFlag(account, attempt, 2, "shield_spent")),
                () -> assertChargesReconcile(shield));

        // Rectified back while it is still reserved: the charge returns and the reservation stays.
        rectify(account, attempt, 3, "APPROVED", "50.00");
        assertAll(
                () -> assertEquals("RESERVED", itemStatus(shield)),
                () -> assertEquals(2, remainingUses(shield)),
                () -> assertChargesReconcile(shield));

        rectify(account, attempt, 4, "DISAPPROVE", "0");
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, next, "APPROVED", "10.00", shield));
        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals("EQUIPPED", itemStatus(shield), "not spent by the next attempt: back to its row"),
                () -> assertEquals(1, remainingUses(shield)),
                () -> assertChargesReconcile(shield),
                () -> assertEquals(List.of(), rejections(account)));
    }

    @Test
    void theLastChargeReservedByTheNextAttemptSavesOneLifeOnly() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SINGLE_CHARGE_ITEM, SHIELD, ABSORB_FAILURE);
        String attempt = settle(account, "APPROVED", "50.00", shield);
        String next = UUID.randomUUID().toString();
        reserve(account, next).andExpect(status().isCreated());

        rectify(account, attempt, 2, "DISAPPROVE", "0");
        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals("CONSUMED", itemStatus(shield)),
                () -> assertEquals(0, remainingUses(shield)),
                () -> assertChargesReconcile(shield));

        // One charge saves one life: the next attempt no longer has the shield.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, next, "DISAPPROVE", "0", shield));
        assertAll(
                () -> assertLives(account, 2, 1),
                () -> assertEquals("CONSUMED", itemStatus(shield)),
                () -> assertChargesReconcile(shield),
                () -> assertEquals(List.of(), rejections(account)));
    }

    // ---- a recovery -------------------------------------------------------------------------

    @Test
    void anApprovalAtTheMaximumWonNoLifeSoRectifyingItTakesNone() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, completedRecovery(account, attempt,
                "APPROVED"));
        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(0, ledgerRows("lives_ledgers", account), "at the maximum: no entry"));

        rectify(account, attempt, 2, "DISAPPROVE", "0");
        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(0, ledgerRows("lives_ledgers", account), "no life won, none taken"),
                () -> assertFalse(revisionFlag(account, attempt, 2, "life_recovered")),
                () -> assertEquals(0, lastAdjusted(account).get("life_delta").asInt()),
                () -> assertEquals("RECOVERY_FAILED", lastAdjusted(account).get("life_reason").asText()),
                () -> assertEquals(0, lastAdjusted(account).get("net_life_delta").asInt()),
                () -> assertBalance(account, "0.00"));

        // Approved again with the student still at the maximum: the entry is zero and no life is won.
        rectify(account, attempt, 3, "APPROVED", "0");
        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT")),
                () -> assertEquals(0, lastLivesQuantity(account)),
                () -> assertFalse(revisionFlag(account, attempt, 3, "life_recovered")),
                () -> assertEquals(0, lastAdjusted(account).get("life_delta").asInt()),
                () -> assertEquals("RECOVERY_AT_MAXIMUM", lastAdjusted(account).get("life_reason").asText()));
    }

    // RCT-10b: the student is below the maximum when the approval comes back, so this time it wins.
    @Test
    void anApprovalThatWonNothingWinsTheLifeIfTheStudentIsBelowTheMaximumWhenItComesBack() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, completedRecovery(account, attempt,
                "APPROVED"));
        rectify(account, attempt, 2, "DISAPPROVE", "0");
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = 2 WHERE id = ?", account.id().toString());

        rectify(account, attempt, 3, "APPROVED", "0");

        assertAll(
                () -> assertEquals(3, intColumn(account, "current_lives")),
                () -> assertEquals(1, lastLivesQuantity(account)),
                () -> assertTrue(revisionFlag(account, attempt, 3, "life_recovered")),
                () -> assertEquals(1, lastAdjusted(account).get("life_delta").asInt()),
                () -> assertEquals("LIFE_RECOVERED", lastAdjusted(account).get("life_reason").asText()));
    }

    @Test
    void aDisapprovedRecoveryGivesItsLifeWhenItBecomesApprovedButNeverAboveTheMaximum() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, completedRecovery(account, attempt,
                "DISAPPROVE"));
        assertLives(account, 3, 0);

        rectify(account, attempt, 2, "APPROVED", "0");

        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT")),
                () -> assertEquals(0, lastLivesQuantity(account)),
                () -> assertEquals(0, lastAdjusted(account).get("life_delta").asInt()));
    }

    // ---- what is refused --------------------------------------------------------------------

    @Test
    void reservedLivesBlockTheMovementAndNothingIsWrittenNotEvenTheCoins() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00", null);
        // A pending hold needs all the lives: taking one would leave it uncovered.
        jdbcTemplate.update("UPDATE student_accounts SET reserved_lives = 3 WHERE id = ?", account.id().toString());
        Map<String, Integer> before = outboxEventTypes(account);

        rectify(account, attempt, 2, "DISAPPROVE", "0");

        assertAll(
                () -> assertEquals(List.of("ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS"), rejections(account)),
                () -> assertLives(account, 3, 0),
                () -> assertBalance(account, "50.00"),
                () -> assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_DEBIT"),
                        "the coins were written first and rolled back with the rest"),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_LOSS_ADJUSTMENT_DEBIT")),
                () -> assertEquals(0, revisionRows(account, attempt)),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_ADJUSTMENT_REJECTED", 1)));
    }

    @Test
    void aRecoveryWithoutLivesToTakeIsRejectedWithItsOwnReasonAndNothingIsWritten() throws Exception {
        // Below the maximum the recovery won a life; the student spent every life meanwhile.
        Fixture account = account(INITIAL_LIVES - 1);
        String attempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, completedRecovery(account, attempt,
                "APPROVED"));
        // No hold pending.
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = 0 WHERE id = ?", account.id().toString());
        Map<String, Integer> before = outboxEventTypes(account);

        rectify(account, attempt, 2, "DISAPPROVE", "0");

        assertAll(
                () -> assertEquals(List.of("NO_LIFE_TO_TAKE"), rejections(account)),
                () -> assertEquals(0, intColumn(account, "current_lives")),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT")),
                () -> assertEquals(0, revisionRows(account, attempt)),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_ADJUSTMENT_REJECTED", 1)));
    }

    @Test
    void aTechnicalFailureAfterTheLifeWasWrittenLeavesNothingBehind() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00", null);
        // Courses is down: a rectification to disapproved needs no maximum, so it works.
        when(lifeParameters.prefetched(any())).thenThrow(new LifeParametersUnavailableException());
        rectify(account, attempt, 2, "DISAPPROVE", "0");
        assertLives(account, 2, 1);

        // The life has to come back and the maximum is unknown: the event is retried, nothing is kept.
        String eventId = trackEvent(UUID.randomUUID().toString());
        String payload = rectifiedPayload(account, attempt, 3, "APPROVED", "50.00");
        Map<String, Integer> before = outboxEventTypes(account);
        assertThrows(LifeParametersUnavailableException.class,
                () -> deliver(CHALLENGES_EVENTS, TYPE, MOTOR, account, payload, eventId));
        assertAll(
                () -> assertLives(account, 2, 1),
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(1, revisionRows(account, attempt)),
                () -> assertFalse(isRegistered(eventId), "the idempotency row rolls back too"),
                () -> assertPublished(account, before, Map.of()));

        reset(lifeParameters);
        CohortLivesStub.answer(lifeParameters, CohortLivesStub.DEFAULT_LIVES, CohortLivesStub.DEFAULT_LIVES);
        deliver(CHALLENGES_EVENTS, TYPE, MOTOR, account, payload, eventId);
        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertBalance(account, "50.00"));
    }

    // ---- the reversal of a rectified attempt ------------------------------------------------

    @Test
    void theReversalOfAnAttemptThatLostItsLifeByRectificationGivesItBackAndBlocksAnotherRectification()
            throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00", null);
        rectify(account, attempt, 2, "DISAPPROVE", "0");
        assertLives(account, 2, 1);
        String debitId = jdbcTemplate.queryForObject("SELECT id FROM lives_ledgers WHERE account_id = ?"
                + " AND movement_type = 'CHALLENGE_LOSS_ADJUSTMENT_DEBIT'", String.class, account.id().toString());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "50.00", null)));

        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "LIFE_REVERSAL")),
                () -> assertEquals(debitId, jdbcTemplate.queryForObject("SELECT reversion_of_id FROM lives_ledgers"
                        + " WHERE account_id = ? AND movement_type = 'LIFE_REVERSAL'", String.class,
                        account.id().toString()), "the reversal points at the loss that was in force"),
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(0L, livesLedger.sumNetLivesLost(account.id())),
                () -> assertPublished(account, before, Map.of("MOVEMENT_REVERSED", 2, "LIFE_MOVEMENT_REVERSED", 1,
                        "LIQUIDATION_REVERSED", 1)));

        rectify(account, attempt, 3, "APPROVED", "50.00");
        assertEquals(List.of("ATTEMPT_ALREADY_REVERSED"), rejections(account));
    }

    @Test
    void theReversalGivesBackTheChargeThatARectificationSpentEvenIfMotorDidNotListIt() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, TWO_CHARGE_ITEM, SHIELD, ABSORB_FAILURE);
        String attempt = settle(account, "APPROVED", "50.00", shield);
        rectify(account, attempt, 2, "DISAPPROVE", "0");
        assertEquals(1, remainingUses(shield));

        // Motor repeats its closure: the shield was listed there and kept, never spent by the closure.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "50.00", shield)));

        assertAll(
                () -> assertEquals(2, remainingUses(shield)),
                () -> assertEquals(1, transitionRows(shield, "CHARGE_RESTORED")),
                () -> assertChargesReconcile(shield),
                () -> assertLives(account, 3, 0),
                () -> assertBalance(account, "0.00"));
    }

    @Test
    void anApprovalAtTheMaximumWonNoLifeSoItsReversalHasNothingToReverse() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, completedRecovery(account, attempt,
                "APPROVED"));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completedRecovery(account, attempt, "APPROVED")));

        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(0, ledgerRows("lives_ledgers", account)),
                () -> assertEquals(List.of("NOTHING_TO_REVERSE"), reversalRejections(account)),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_REVERSAL_REJECTED", 1)));
    }

    // The same end as the direct reversal: approved at the maximum, rectified, then reversed.
    @Test
    void anApprovalAtTheMaximumRectifiedAndThenReversedEndsAtTheMaximumWithNoLoss() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, completedRecovery(account, attempt,
                "APPROVED"));
        rectify(account, attempt, 2, "DISAPPROVE", "0");

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completedRecovery(account, attempt, "APPROVED")));

        assertAll(
                () -> assertLives(account, 3, 0),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "LIFE_REVERSAL")),
                () -> assertEquals(List.of("NOTHING_TO_REVERSE"), reversalRejections(account)));
    }

    @Test
    void aRecoveryThatWonALifeIsReversedTakingItAndBlocksAnotherReversalAndRectification() throws Exception {
        Fixture account = account(INITIAL_LIVES - 1);
        String attempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, completedRecovery(account, attempt,
                "APPROVED"));
        assertEquals(3, intColumn(account, "current_lives"));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completedRecovery(account, attempt, "APPROVED")));

        assertAll(
                () -> assertEquals(2, intColumn(account, "current_lives")),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "LIFE_REVERSAL")));

        // Reversed once: neither another reversal nor a rectification gets through.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completedRecovery(account, attempt, "APPROVED")));
        rectify(account, attempt, 2, "DISAPPROVE", "0");
        assertAll(
                () -> assertEquals(2, intColumn(account, "current_lives")),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "LIFE_REVERSAL")),
                () -> assertEquals(List.of("ATTEMPT_ALREADY_REVERSED"), rejections(account)));
    }

    // ---- fixtures and reads ----------------------------------------------------------------

    /** Reserves the attempt with a life at stake and closes it with the verdict, the coins and the item of Motor. */
    private String settle(Fixture account, String verdict, String coins, UUID usedItem) throws Exception {
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, verdict, coins, usedItem));
        return attempt;
    }

    private void rectify(Fixture account, String attempt, int revision, String verdict, String coins) {
        dispatch(CHALLENGES_EVENTS, TYPE, MOTOR, account, rectifiedPayload(account, attempt, revision, verdict,
                coins));
    }

    private static String rectifiedPayload(Fixture account, String attempt, int revision, String verdict,
                                           String coins) {
        return """
                {"id_user": "%s", "id_course": "%s", "challenge_id": "%s", "id_attempt": "%s",
                 "result_revision": %d, "status": "%s", "target_coins": %s}
                """.formatted(account.student(), account.course(), MOTOR_CHALLENGE_ID, attempt, revision, verdict,
                coins);
    }

    /** The closure of Motor, repeated, with the three fields of a reversal. */
    private static String reversed(String closure) {
        int end = closure.lastIndexOf('}');
        return closure.substring(0, end) + ", \"reason\": \"Intento invalidado\", \"requested_by\": \""
                + PROFESSOR_ID + "\", \"requested_by_role\": \"PROFESSOR\"}";
    }

    /**
     * The lives of the account against its ledger: the fixture starts with the initial lives and no
     * entry, so the entries add up to what the account gained or lost since, and the lost lives are the
     * net of the losses and the ones that came back.
     */
    private void assertLives(Fixture account, int currentLives, int totalLivesLost) {
        long entries = jdbcTemplate.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM lives_ledgers"
                + " WHERE account_id = ?", Long.class, account.id().toString());
        assertAll(
                () -> assertEquals(currentLives, intColumn(account, "current_lives"), "current_lives"),
                () -> assertEquals(totalLivesLost, intColumn(account, "total_lives_lost"), "total_lives_lost"),
                () -> assertEquals(currentLives - INITIAL_LIVES, entries, "the ledger adds up to the lives"),
                () -> assertEquals(totalLivesLost, livesLedger.sumNetLivesLost(account.id()),
                        "the reconciliation of the lost lives"));
    }

    /** max_charges - remaining_uses = spent - given back, counting what a rectification moved. */
    private void assertChargesReconcile(UUID item) {
        Integer spentOut = jdbcTemplate.queryForObject("SELECT max_charges - remaining_uses FROM inventory_items"
                + " WHERE id = ?", Integer.class, item.toString());
        Integer net = jdbcTemplate.queryForObject("SELECT COALESCE(SUM(CASE WHEN charge_spent = 1 THEN 1"
                + " WHEN transition_type IN ('CHARGE_RESTORED', 'RECTIFICATION_RESTORED') THEN -1 ELSE 0 END), 0)"
                + " FROM inventory_item_transitions WHERE item_id = ?", Integer.class, item.toString());
        assertEquals(spentOut, net, "the charges of the item against its registry");
    }

    private int transitionRows(UUID item, String type) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_item_transitions WHERE item_id = ?"
                + " AND transition_type = ?", Integer.class, item.toString(), type);
    }

    private int lastLivesQuantity(Fixture account) {
        return jdbcTemplate.queryForObject("SELECT quantity FROM lives_ledgers WHERE account_id = ?"
                + " ORDER BY created_datetime DESC, id DESC LIMIT 1", Integer.class, account.id().toString());
    }

    private boolean revisionFlag(Fixture account, String attempt, int revision, String column) {
        Integer flag = jdbcTemplate.queryForObject("SELECT " + column + " FROM challenge_result_revisions"
                + " WHERE account_id = ? AND challenge_id = ? AND result_revision = ?", Integer.class,
                account.id().toString(), attempt, revision);
        return flag != null && flag == 1;
    }

    private int revisionRows(Fixture account, String attempt) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM challenge_result_revisions WHERE account_id = ?"
                + " AND challenge_id = ?", Integer.class, account.id().toString(), attempt);
    }

    /** Last LIQUIDATION_ADJUSTED the account published. */
    private JsonNode lastAdjusted(Fixture account) throws Exception {
        List<String> payloads = jdbcTemplate.queryForList("SELECT payload FROM outbox_events WHERE partition_key = ?"
                + " AND event_type = 'LIQUIDATION_ADJUSTED' ORDER BY id", String.class, account.partitionKey());
        return mapper.readTree(payloads.get(payloads.size() - 1));
    }

    /** Last event of that type the account published. */
    private JsonNode outboxPayloadOf(Fixture account, String eventType) throws Exception {
        List<String> payloads = jdbcTemplate.queryForList("SELECT payload FROM outbox_events WHERE partition_key = ?"
                + " AND event_type = ? ORDER BY id", String.class, account.partitionKey(), eventType);
        return mapper.readTree(payloads.get(payloads.size() - 1));
    }

    /** Reasons of the LIQUIDATION_REVERSAL_REJECTED the account published, oldest first. */
    private List<String> reversalRejections(Fixture account) throws Exception {
        List<String> reasons = new ArrayList<>();
        for (String payload : jdbcTemplate.queryForList("SELECT payload FROM outbox_events WHERE partition_key = ?"
                + " AND event_type = 'LIQUIDATION_REVERSAL_REJECTED' ORDER BY id", String.class,
                account.partitionKey())) {
            reasons.add(mapper.readTree(payload).get("reason").asText());
        }
        return reasons;
    }

    /** Reasons of the LIQUIDATION_ADJUSTMENT_REJECTED the account published, oldest first. */
    private List<String> rejections(Fixture account) throws Exception {
        List<String> reasons = new ArrayList<>();
        for (String payload : jdbcTemplate.queryForList("SELECT payload FROM outbox_events WHERE partition_key = ?"
                + " AND event_type = 'LIQUIDATION_ADJUSTMENT_REJECTED' ORDER BY id", String.class,
                account.partitionKey())) {
            reasons.add(mapper.readTree(payload).get("reason").asText());
        }
        return reasons;
    }
}
