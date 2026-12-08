package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.services.coins.ChallengeAdjustmentService;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The rectification of the grade of a settled attempt (CHALLENGE_RESULT_RECTIFIED) against the real
 * database. These scenarios are about coins (no life is at stake in them), and the coins only move
 * when the verdict changes: the balance, the ledger, the revision registry and the answers to Motor
 * must agree at every step, a rejection
 * leaves the tables untouched, and a reversal afterwards gives back the net of the attempt. The
 * settlement that is rectified is the real one, closed through the same handlers as in production.
 */
@TestPropertySource(properties = "app.challenges.rectification.enabled=true")
class ChallengeRectificationMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String PROFESSOR_ID = "5d2d7f3a-1f0e-4b53-9d0b-2f6a1d8b7c11";
    private static final String TYPE = "CHALLENGE_RESULT_RECTIFIED";
    private static final int WAIT_SECONDS = 30;

    /** Spied only to make the flow fail right after the adjustment was written. */
    @MockitoSpyBean
    private ChallengeAdjustmentService adjustmentSpy;

    /** The registry and the reversals point at the account: the fixture deletes them first. */
    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM coins_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", id);
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", id);
        jdbcTemplate.update("DELETE FROM challenge_result_revisions WHERE account_id = ?", id);
        super.deleteDomainData(accountId);
    }

    // ---- verdict changes and the reversal of the net --------------------------------------

    @Test
    void approvedToDisapprovedToApprovedMovesCoinsEachTimeAndTheReversalGivesBackTheNet() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00");
        assertBalance(account, "50.00");

        Map<String, Integer> beforeDown = outboxEventTypes(account);
        rectify(account, attempt, 2, "DISAPPROVE", "0");
        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertReconciled(account),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_DEBIT")),
                () -> assertEquals("DISAPPROVE", latestVerdict(account, attempt)),
                () -> assertPublished(account, beforeDown, Map.of("BALANCE_DEBITED", 1, "LIQUIDATION_ADJUSTED", 1)));
        JsonNode down = lastAdjusted(account);
        assertAll(
                () -> assertEquals(0, new BigDecimal("-50.00").compareTo(down.get("coins_delta").decimalValue())),
                () -> assertEquals(0, BigDecimal.ZERO.compareTo(down.get("coins_total").decimalValue())),
                () -> assertEquals(2, down.get("result_revision").asInt()),
                () -> assertEquals(attempt, down.get("attempt_id").asText()));

        Map<String, Integer> beforeUp = outboxEventTypes(account);
        rectify(account, attempt, 3, "APPROVED", "50.00");
        assertAll(
                () -> assertBalance(account, "50.00"),
                () -> assertReconciled(account),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_CREDIT")),
                () -> assertEquals("APPROVED", latestVerdict(account, attempt)),
                () -> assertPublished(account, beforeUp, Map.of("BALANCE_CREDITED", 1, "LIQUIDATION_ADJUSTED", 1)),
                () -> assertEquals(0, new BigDecimal("50.00")
                        .compareTo(lastAdjusted(account).get("coins_total").decimalValue())));

        Map<String, Integer> beforeReversal = outboxEventTypes(account);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "50.00", null)));
        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertReconciled(account),
                () -> assertEquals(3, ledgerCount("coins_ledgers", account, "COINS_REVERSAL"),
                        "one compensating entry per original entry"),
                () -> assertPublished(account, beforeReversal,
                        Map.of("MOVEMENT_REVERSED", 3, "LIQUIDATION_REVERSED", 1)));

        // A reversed attempt is not rectified any more, and nothing is written.
        Map<String, Integer> beforeRefused = outboxEventTypes(account);
        rectify(account, attempt, 4, "APPROVED", "50.00");
        assertAll(
                () -> assertEquals(List.of("ATTEMPT_ALREADY_REVERSED"), rejections(account)),
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(2, revisionRows(account, attempt)),
                () -> assertPublished(account, beforeRefused, Map.of("LIQUIDATION_ADJUSTMENT_REJECTED", 1)));
    }

    @Test
    void disapprovedToApprovedCreditsTheAmountAndAnotherApprovedRevisionIsDiscarded() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "DISAPPROVE", "0");
        assertBalance(account, "0.00");

        rectify(account, attempt, 2, "APPROVED", "30.00");
        assertAll(
                () -> assertBalance(account, "30.00"),
                () -> assertReconciled(account),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_CREDIT")));

        // The verdict does not change: nothing is written, the revision is recorded with 0 applied.
        Map<String, Integer> before = outboxEventTypes(account);
        rectify(account, attempt, 3, "APPROVED", "99.00");
        assertAll(
                () -> assertBalance(account, "30.00"),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_CREDIT")),
                () -> assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_DEBIT")),
                () -> assertEquals(2, revisionRows(account, attempt)),
                () -> assertEquals(0, BigDecimal.ZERO.compareTo(appliedCoins(account, attempt, 3))),
                () -> assertEquals(0, new BigDecimal("99.00").compareTo(targetCoins(account, attempt, 3))),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_ADJUSTED", 1)));
        JsonNode answer = lastAdjusted(account);
        assertEquals(0, BigDecimal.ZERO.compareTo(answer.get("coins_delta").decimalValue()));
        assertEquals(0, new BigDecimal("30.00").compareTo(answer.get("coins_total").decimalValue()));
    }

    @Test
    void aNormalApprovedWithZeroCoinsIsRectifiedAndItsReversalGivesBackOnlyTheAdjustment() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "0");
        assertEquals(0, ledgerRows("coins_ledgers", account), "a zero-coin approval writes no entry");

        rectify(account, attempt, 2, "DISAPPROVE", "0");
        rectify(account, attempt, 3, "APPROVED", "40.00");
        assertAll(
                () -> assertBalance(account, "40.00"),
                () -> assertReconciled(account),
                () -> assertEquals(1, ledgerRows("coins_ledgers", account),
                        "only the up adjustment: the first change had nothing to take back"),
                () -> assertEquals(2, revisionRows(account, attempt)));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "0", null)));

        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertReconciled(account),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "COINS_REVERSAL")),
                () -> assertEquals(List.of(), reversalRejections(account)));
    }

    @Test
    void anLlmNeverCreditsCoinsEvenWhenItIsRectified() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedLlm(account, attempt, "APPROVED", null, null));
        assertEquals(0, ledgerRows("coins_ledgers", account));

        rectify(account, attempt, 2, "DISAPPROVE", "0");
        rectify(account, attempt, 3, "APPROVED", "25.00");

        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertReconciled(account),
                () -> assertEquals(0, ledgerRows("coins_ledgers", account)),
                () -> assertEquals(2, revisionRows(account, attempt)));
    }

    @Test
    void aLivesRecoveryNeverMovesCoinsButItsLifeFollowsTheVerdict() throws Exception {
        Fixture account = account(1);
        String attempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, attempt, "APPROVED"));
        Map<String, Integer> before = outboxEventTypes(account);
        int livesRows = ledgerRows("lives_ledgers", account);

        rectify(account, attempt, 2, "DISAPPROVE", "0");
        rectify(account, attempt, 3, "APPROVED", "30.00");

        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(0, ledgerRows("coins_ledgers", account)),
                () -> assertEquals(2, revisionRows(account, attempt)),
                () -> assertEquals("APPROVED", latestVerdict(account, attempt)),
                () -> assertEquals(0, BigDecimal.ZERO.compareTo(appliedCoins(account, attempt, 3))),
                () -> assertEquals(livesRows + 2, ledgerRows("lives_ledgers", account),
                        "the life is taken and given back"),
                () -> assertEquals(2, intColumn(account, "current_lives")),
                () -> assertPublished(account, before,
                        Map.of("LIFE_DEBITED", 1, "LIFE_CREDITED", 1, "LIQUIDATION_ADJUSTED", 2)));
        assertEquals(0, BigDecimal.ZERO.compareTo(lastAdjusted(account).get("coins_delta").decimalValue()));
    }

    // ---- coins that cannot move ----------------------------------------------------------

    @Test
    void reservedCoinsBlockTheDebitAndNothingIsWritten() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00");
        jdbcTemplate.update("UPDATE student_accounts SET reserved_balance = 30.00 WHERE id = ?",
                account.id().toString());
        Map<String, Integer> before = outboxEventTypes(account);

        rectify(account, attempt, 2, "DISAPPROVE", "0");

        assertAll(
                () -> assertEquals(List.of("ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS"), rejections(account)),
                () -> assertBalance(account, "50.00"),
                () -> assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_DEBIT")),
                () -> assertEquals(0, revisionRows(account, attempt)),
                () -> assertEquals(30, jdbcTemplate.queryForObject("SELECT reserved_balance FROM student_accounts"
                        + " WHERE id = ?", Integer.class, account.id().toString()), "the holds are untouched"),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_ADJUSTMENT_REJECTED", 1)));
    }

    @Test
    void coinsAlreadySpentLeaveTheBalanceNegativeWithoutReservations() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00");
        // The student spent 40 of the 50: the ledger of the purchase is not part of this scenario.
        jdbcTemplate.update("UPDATE student_accounts SET total_balance = 10.00 WHERE id = ?",
                account.id().toString());

        rectify(account, attempt, 2, "DISAPPROVE", "0");

        assertAll(
                () -> assertBalance(account, "-40.00"),
                () -> assertEquals(List.of(), rejections(account)),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_DEBIT")),
                () -> assertEquals(1, revisionRows(account, attempt)));
    }

    // ---- order, duplicates and conflicts --------------------------------------------------

    @Test
    void theSameEventRedeliveredChangesNothingAndAnswersNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00");
        String payload = rectifiedPayload(account, attempt, 2, "DISAPPROVE", "0");
        String eventId = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, TYPE, MOTOR, account, payload, eventId);
        Map<String, Integer> before = outboxEventTypes(account);

        deliver(CHALLENGES_EVENTS, TYPE, MOTOR, account, payload, eventId);

        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_DEBIT")),
                () -> assertPublished(account, before, Map.of()));
    }

    @Test
    void theSameRevisionWithTheSameContentAndANewEventIdIsAnAdjustmentWithoutMovement() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00");
        rectify(account, attempt, 2, "DISAPPROVE", "0");
        Map<String, Integer> before = outboxEventTypes(account);

        rectify(account, attempt, 2, "DISAPPROVE", "0");

        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_DEBIT")),
                () -> assertEquals(1, revisionRows(account, attempt)),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_ADJUSTED", 1)));
        assertEquals(0, BigDecimal.ZERO.compareTo(lastAdjusted(account).get("coins_delta").decimalValue()));
    }

    @Test
    void theSameRevisionWithAnotherContentIsAConflictAndAnOlderOneIsStale() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00");
        rectify(account, attempt, 3, "DISAPPROVE", "0");

        rectify(account, attempt, 3, "APPROVED", "50.00");
        rectify(account, attempt, 2, "APPROVED", "50.00");

        assertAll(
                () -> assertEquals(List.of("REVISION_CONFLICT", "STALE_REVISION"), rejections(account)),
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(1, revisionRows(account, attempt)),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_DEBIT")),
                () -> assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_CREDIT")));
    }

    @Test
    void aJumpInRevisionsIsApplied() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "DISAPPROVE", "0");
        rectify(account, attempt, 2, "DISAPPROVE", "0");

        rectify(account, attempt, 7, "APPROVED", "20.00");

        assertAll(
                () -> assertBalance(account, "20.00"),
                () -> assertEquals(List.of(), rejections(account)),
                () -> assertEquals(7, latestRevision(account, attempt)));
    }

    @Test
    void aRejectionRegistersTheEventSoItIsNotAnsweredTwiceButANewEventIdIsApplied() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String payload = rectifiedPayload(account, attempt, 2, "APPROVED", "30.00");
        String refusedEvent = UUID.randomUUID().toString();

        // Before the closure: nothing was settled yet.
        dispatch(CHALLENGES_EVENTS, TYPE, MOTOR, account, payload, refusedEvent);
        deliver(CHALLENGES_EVENTS, TYPE, MOTOR, account, payload, refusedEvent);

        assertEquals(List.of("ATTEMPT_NOT_SETTLED"), rejections(account));
        assertTrue(isRegistered(refusedEvent));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));
        // Motor resends with a new event_id once it hears LIQUIDATION_APPLIED.
        dispatch(CHALLENGES_EVENTS, TYPE, MOTOR, account, payload, UUID.randomUUID().toString());

        assertAll(
                () -> assertBalance(account, "30.00"),
                () -> assertEquals(List.of("ATTEMPT_NOT_SETTLED"), rejections(account)),
                () -> assertEquals(1, revisionRows(account, attempt)));
    }

    @Test
    void anAbortedAttemptIsNotRectified() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));

        rectify(account, attempt, 2, "APPROVED", "30.00");

        assertAll(
                () -> assertEquals(List.of("ATTEMPT_NOT_SETTLED"), rejections(account)),
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(0, revisionRows(account, attempt)));
    }

    @Test
    void aRepeatedClosureAfterAnAdjustmentDoesNotCreditAgain() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00");
        rectify(account, attempt, 2, "DISAPPROVE", "0");

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        assertAll(
                () -> assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt)),
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT")));
    }

    @Test
    void anInactiveAccountAndAMissingAccountAreRejected() throws Exception {
        Fixture inactive = account(INITIAL_LIVES);
        String attempt = settle(inactive, "APPROVED", "50.00");
        deactivate(inactive);
        rectify(inactive, attempt, 2, "DISAPPROVE", "0");

        Fixture missing = new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        rectify(missing, UUID.randomUUID().toString(), 2, "DISAPPROVE", "0");
        try {
            assertAll(
                    () -> assertEquals(List.of("ACCOUNT_INACTIVE"), rejections(inactive)),
                    () -> assertEquals(List.of("ACCOUNT_NOT_FOUND"), rejections(missing)));
        } finally {
            deleteOutboxOf(missing);
        }
    }

    @Test
    void aBadRevisionVerdictOrTotalIsRejectedBeforeTheDatabaseWithTheFieldNames() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00");

        dispatch(CHALLENGES_EVENTS, TYPE, MOTOR, account,
                rectifiedPayload(account, attempt, 0, "DISAPPROVE", "10"));

        JsonNode answer = lastRejection(account);
        assertAll(
                () -> assertEquals("INVALID_PAYLOAD", answer.get("reason").asText()),
                () -> assertEquals("[\"result_revision\",\"target_coins\"]", answer.get("invalid_fields").toString()),
                () -> assertBalance(account, "50.00"),
                () -> assertEquals(0, revisionRows(account, attempt)));
    }

    // ---- atomicity and concurrency --------------------------------------------------------

    @Test
    void aTechnicalFailureAfterTheAdjustmentWasWrittenLeavesNothingBehind() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00");
        String eventId = trackEvent(UUID.randomUUID().toString());
        String payload = rectifiedPayload(account, attempt, 2, "DISAPPROVE", "0");
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("forced after the adjustment was written");
        }).when(adjustmentSpy).applyAdjustment(any(), any(), any(), anyInt());
        Map<String, Integer> before = outboxEventTypes(account);

        try {
            assertThrows(IllegalStateException.class,
                    () -> deliver(CHALLENGES_EVENTS, TYPE, MOTOR, account, payload, eventId));

            // The debit was really written before it failed: nothing of it may survive.
            assertAll(
                    () -> assertBalance(account, "50.00"),
                    () -> assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_DEBIT")),
                    () -> assertEquals(0, revisionRows(account, attempt)),
                    () -> assertFalse(isRegistered(eventId), "the idempotency row rolls back too"),
                    () -> assertPublished(account, before, Map.of()));
        } finally {
            reset(adjustmentSpy);
        }
        deliver(CHALLENGES_EVENTS, TYPE, MOTOR, account, payload, eventId);
        assertBalance(account, "0.00");
    }

    @Test
    void twoRectificationsOfTheSameAttemptAreSerializedByTheLockOfTheAccount() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00");
        String down = rectifiedPayload(account, attempt, 2, "DISAPPROVE", "0");
        String up = rectifiedPayload(account, attempt, 3, "APPROVED", "50.00");
        String downEvent = trackEvent(UUID.randomUUID().toString());
        String upEvent = trackEvent(UUID.randomUUID().toString());
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> running = new ArrayList<>();
            running.add(pool.submit(() -> deliverAfter(start, account, down, downEvent)));
            running.add(pool.submit(() -> deliverAfter(start, account, up, upEvent)));
            start.countDown();
            for (Future<?> one : running) {
                one.get(WAIT_SECONDS, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        // Revision 2 then 3 gives -50 and +50; revision 3 first leaves the verdict as it is and the
        // revision 2 that follows is stale. In both orders the balance and the registry agree.
        assertAll(
                () -> assertBalance(account, "50.00"),
                () -> assertReconciled(account),
                () -> assertEquals(3, latestRevision(account, attempt)),
                () -> assertEquals("APPROVED", latestVerdict(account, attempt)),
                () -> assertEquals(ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_DEBIT"),
                        ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_CREDIT")));
    }

    // ---- the revision of each rectification on the ledgers (tpi-accounting#456) -----------

    @Test
    void eachRectificationKeepsItsRevisionOnTheCoinsAndLivesEntriesAndOnTheirMirrors() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        rectify(account, attempt, 2, "DISAPPROVE", "0");
        rectify(account, attempt, 3, "APPROVED", "50.00");

        List<String> coins = List.of("CHALLENGE_CREDIT:-", "CHALLENGE_ADJUSTMENT_DEBIT:2",
                "CHALLENGE_ADJUSTMENT_CREDIT:3");
        List<String> lives = List.of("CHALLENGE_LOSS_ADJUSTMENT_DEBIT:2", "CHALLENGE_LOSS_ADJUSTMENT_CREDIT:3");
        assertAll(
                () -> assertEquals(coins, ledgerRevisions("coins_ledgers", account, attempt)),
                () -> assertEquals(lives, ledgerRevisions("lives_ledgers", account, attempt)),
                () -> assertEquals(coins, ledgerRevisions("coins_ledgers_audit", account, attempt),
                        "the trigger copies the revision to the mirror"),
                () -> assertEquals(lives, ledgerRevisions("lives_ledgers_audit", account, attempt),
                        "the trigger copies the revision to the mirror"));
    }

    @Test
    void theDatabaseKeepsTheLivesRevisionOnlyOnAnAdjustmentAndFromOne() {
        Fixture account = account(INITIAL_LIVES);

        assertDoesNotThrow(() -> rawLivesEntry(account, "CHALLENGE_LOSS_ADJUSTMENT_DEBIT", 1));
        assertDoesNotThrow(() -> rawLivesEntry(account, "CHALLENGE_LOSS_ADJUSTMENT_DEBIT", null));
        for (Object[] refused : List.of(new Object[] {"CHALLENGE_DEDUCT", 1},
                new Object[] {"CHALLENGE_LOSS_ADJUSTMENT_DEBIT", 0})) {
            // MySQL error 3819 has no mapping in Spring: the name of the constraint proves the CHECK.
            DataAccessException rejected = assertThrows(DataAccessException.class,
                    () -> rawLivesEntry(account, (String) refused[0], (Integer) refused[1]));
            assertTrue(String.valueOf(rejected.getMessage()).contains("chk_lives_ledgers_result_revision"),
                    "rejected by the CHECK of the revision: " + rejected.getMessage());
        }
    }

    // ---- fixtures and reads ----------------------------------------------------------------

    /**
     * Reserves the attempt and closes it with the verdict and the coins of Motor. No life is at
     * stake, so these scenarios are about coins only: the life and the shield of a rectification
     * are proved in ChallengeRectificationLivesMySqlIntegrationTest.
     */
    private String settle(Fixture account, String verdict, String coins) throws Exception {
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, verdict, coins, null));
        return attempt;
    }

    private void rectify(Fixture account, String attempt, int revision, String verdict, String coins) {
        dispatch(CHALLENGES_EVENTS, TYPE, MOTOR, account, rectifiedPayload(account, attempt, revision, verdict, coins));
    }

    private void deliverAfter(CountDownLatch start, Fixture account, String payload, String eventId) {
        try {
            assertTrue(start.await(WAIT_SECONDS, TimeUnit.SECONDS), "the start was never given");
            deliver(CHALLENGES_EVENTS, TYPE, MOTOR, account, payload, eventId);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The rectification of Motor: XP and the audit fields travel too, and Accounting ignores them. */
    private static String rectifiedPayload(Fixture account, String attempt, int revision, String verdict,
                                           String coins) {
        return """
                {"id_user": "%s", "id_course": "%s", "challenge_id": "%s", "id_attempt": "%s",
                 "content_type": "THEORETICAL", "result_revision": %d, "status": "%s", "target_coins": %s,
                 "target_experience": 80, "experience_delta": 10, "previous_status": "DISAPPROVE",
                 "performed_by_user_id": "%s", "reason": "grade corrected by the professor"}
                """.formatted(account.student(), account.course(), MOTOR_CHALLENGE_ID, attempt, revision, verdict,
                coins, PROFESSOR_ID);
    }

    /** The closure of Motor, repeated, with the three fields of a reversal. */
    private static String reversed(String closure) {
        int end = closure.lastIndexOf('}');
        return closure.substring(0, end) + ", \"reason\": \"Intento invalidado\", \"requested_by\": \""
                + PROFESSOR_ID + "\", \"requested_by_role\": \"PROFESSOR\"}";
    }

    /** Sum of the ledger against the stored total: what the reconciliation of coins compares. */
    private void assertReconciled(Fixture account) {
        BigDecimal sum = jdbcTemplate.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM coins_ledgers"
                + " WHERE account_id = ?", BigDecimal.class, account.id().toString());
        assertEquals(0, sum.compareTo(totalBalance(account)), "the ledger and total_balance agree");
    }

    /** Movement type and revision of each entry of the attempt, oldest first; "-" without revision. */
    private List<String> ledgerRevisions(String table, Fixture account, String attempt) {
        return jdbcTemplate.queryForList("SELECT CONCAT(movement_type, ':', COALESCE(result_revision, '-')) FROM "
                + table + " WHERE account_id = ? AND source_reference_id = ? ORDER BY created_datetime, id",
                String.class, account.id().toString(), attempt);
    }

    /** A debit of one life written straight to the table, to check the schema alone. */
    private void rawLivesEntry(Fixture account, String type, Integer revision) {
        jdbcTemplate.update("INSERT INTO lives_ledgers (id, account_id, quantity, lives_after, movement_type,"
                        + " source_reference_id, result_revision, created_user, last_updated_user)"
                        + " VALUES (?, ?, -1, 0, ?, ?, ?, 'u', 'u')",
                UUID.randomUUID().toString(), account.id().toString(), type, UUID.randomUUID().toString(), revision);
    }

    private int revisionRows(Fixture account, String attempt) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM challenge_result_revisions WHERE account_id = ?"
                + " AND challenge_id = ?", Integer.class, account.id().toString(), attempt);
    }

    private int latestRevision(Fixture account, String attempt) {
        return jdbcTemplate.queryForObject("SELECT MAX(result_revision) FROM challenge_result_revisions"
                + " WHERE account_id = ? AND challenge_id = ?", Integer.class, account.id().toString(), attempt);
    }

    private String latestVerdict(Fixture account, String attempt) {
        return jdbcTemplate.queryForObject("SELECT verdict FROM challenge_result_revisions WHERE account_id = ?"
                + " AND challenge_id = ? ORDER BY result_revision DESC LIMIT 1", String.class,
                account.id().toString(), attempt);
    }

    private BigDecimal appliedCoins(Fixture account, String attempt, int revision) {
        return jdbcTemplate.queryForObject("SELECT applied_coins FROM challenge_result_revisions WHERE account_id = ?"
                + " AND challenge_id = ? AND result_revision = ?", BigDecimal.class, account.id().toString(),
                attempt, revision);
    }

    private BigDecimal targetCoins(Fixture account, String attempt, int revision) {
        return jdbcTemplate.queryForObject("SELECT target_coins FROM challenge_result_revisions WHERE account_id = ?"
                + " AND challenge_id = ? AND result_revision = ?", BigDecimal.class, account.id().toString(),
                attempt, revision);
    }

    /** Last LIQUIDATION_ADJUSTED the account published. */
    private JsonNode lastAdjusted(Fixture account) throws Exception {
        List<String> payloads = jdbcTemplate.queryForList("SELECT payload FROM outbox_events WHERE partition_key = ?"
                + " AND event_type = 'LIQUIDATION_ADJUSTED' ORDER BY id", String.class, account.partitionKey());
        return mapper.readTree(payloads.get(payloads.size() - 1));
    }

    private JsonNode lastRejection(Fixture account) throws Exception {
        List<String> payloads = rejectionPayloads(account);
        return mapper.readTree(payloads.get(payloads.size() - 1));
    }

    /** Reasons of the LIQUIDATION_ADJUSTMENT_REJECTED the account published, oldest first. */
    private List<String> rejections(Fixture account) throws Exception {
        List<String> reasons = new ArrayList<>();
        for (String payload : rejectionPayloads(account)) {
            reasons.add(mapper.readTree(payload).get("reason").asText());
        }
        return reasons;
    }

    private List<String> rejectionPayloads(Fixture account) {
        return jdbcTemplate.queryForList("SELECT payload FROM outbox_events WHERE partition_key = ?"
                + " AND event_type = 'LIQUIDATION_ADJUSTMENT_REJECTED' ORDER BY id", String.class,
                account.partitionKey());
    }

    private List<String> reversalRejections(Fixture account) {
        return jdbcTemplate.queryForList("SELECT payload FROM outbox_events WHERE partition_key = ?"
                + " AND event_type = 'LIQUIDATION_REVERSAL_REJECTED' ORDER BY id", String.class,
                account.partitionKey());
    }
}
