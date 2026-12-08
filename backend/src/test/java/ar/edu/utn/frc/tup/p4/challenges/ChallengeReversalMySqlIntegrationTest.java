package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The reversal of a settled attempt (CHALLENGE_REVERSED) against the real database: coins, life and
 * item charges come back together or not at all, every rejection leaves the tables untouched and
 * answers LIQUIDATION_REVERSAL_REJECTED with its reason, and the lives never go above the PAR-12
 * maximum (the lives have a hard cap that the coins do not). The settlement that is reversed is
 * the real one: the attempt is reserved and closed through the same handlers as in production.
 */
class ChallengeReversalMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String PROFESSOR_ID = "5d2d7f3a-1f0e-4b53-9d0b-2f6a1d8b7c11";
    private static final String REASON = "Intento invalidado por el profesor";

    @Autowired
    private LivesLedgerRepository livesLedger;

    @Autowired
    private LivesLedgerWriteService livesLedgerWriter;

    @Autowired
    private TransactionTemplate transactionTemplate;

    /** A reversal row points at its original, so the fixture deletes the reversals first. */
    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM coins_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", id);
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", id);
        super.deleteDomainData(accountId);
    }

    // ---- what comes back ------------------------------------------------------------------

    @Test
    void anApprovedAttemptGivesBackItsCoinsAndTheChargeOfItsItem() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", item));
        assertEquals("CONSUMED", itemStatus(item));
        Map<String, Integer> before = outboxEventTypes(account);
        String eventId = UUID.randomUUID().toString();

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                    reversed(completed(account, attempt, "APPROVED", "50.00", item)), eventId);

            assertEquals(1, audit.lines("ITEM_CHARGE_RESTORED").size());
            assertEquals(1, audit.lines("LIQUIDATION_REVERSED").size());
        }

        Map<String, Object> reversal = jdbcTemplate.queryForMap("SELECT amount, balance_after, reversion_of_id,"
                + " performed_by_actor_id, performed_by_actor_role, description FROM coins_ledgers"
                + " WHERE account_id = ? AND movement_type = 'COINS_REVERSAL'", account.id().toString());
        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(0, new BigDecimal("-50.00").compareTo((BigDecimal) reversal.get("amount"))),
                () -> assertEquals(PROFESSOR_ID, reversal.get("performed_by_actor_id")),
                () -> assertEquals("PROFESSOR", reversal.get("performed_by_actor_role")),
                () -> assertEquals(REASON, reversal.get("description")),
                () -> assertEquals("AVAILABLE", itemStatus(item), "a consumed item comes back to AVAILABLE"),
                () -> assertEquals(1, remainingUses(item)),
                () -> assertNull(jdbcTemplate.queryForObject("SELECT consumed_challenge_id FROM inventory_items"
                        + " WHERE id = ?", String.class, item.toString()), "it forgets the attempt that consumed it"),
                () -> assertEquals(1, restoredRows(item)),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "LIFE_REVERSAL")),
                () -> assertTrue(isRegistered(eventId)),
                // Giving back a charge publishes nothing: only the coins reversal and the answer go out.
                () -> assertPublished(account, before, Map.of("MOVEMENT_REVERSED", 1, "LIQUIDATION_REVERSED", 1)));
        JsonNode answer = outboxPayload(account, "LIQUIDATION_REVERSED");
        assertAll(
                () -> assertEquals(eventId, answer.get("correlation_id").asText()),
                () -> assertEquals(account.student(), answer.get("student_id").asText()),
                () -> assertEquals(account.course(), answer.get("course_id").asText()),
                () -> assertEquals(attempt, answer.get("attempt_id").asText()));
    }

    @Test
    void anAdministratorCanAskForTheReversalToo() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settleApproved(account, "20.00", null);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "20.00", null), REASON, PROFESSOR_ID, "ADMIN"));

        assertBalance(account, "0.00");
        assertEquals("ADMIN", jdbcTemplate.queryForObject("SELECT performed_by_actor_role FROM coins_ledgers"
                + " WHERE account_id = ? AND movement_type = 'COINS_REVERSAL'", String.class, account.id().toString()));
    }

    @Test
    void aDisapprovedAttemptGivesBackTheLostLifeAndForgetsTheLossForTheRanking() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", item));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertEquals(1, intColumn(account, "total_lives_lost"));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "DISAPPROVE", "0", item)));

        Map<String, Object> reversal = jdbcTemplate.queryForMap("SELECT quantity, lives_after, reversion_of_id,"
                + " performed_by_actor_role FROM lives_ledgers WHERE account_id = ? AND movement_type = 'LIFE_REVERSAL'",
                account.id().toString());
        assertAll(
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")),
                () -> assertEquals(0, intColumn(account, "total_lives_lost"), "the loss does not count for the tie-break"),
                () -> assertEquals(1, ((Number) reversal.get("quantity")).intValue()),
                () -> assertEquals(INITIAL_LIVES, ((Number) reversal.get("lives_after")).intValue()),
                () -> assertEquals("PROFESSOR", reversal.get("performed_by_actor_role")),
                () -> assertEquals("AVAILABLE", itemStatus(item)),
                () -> assertEquals(1, restoredRows(item)),
                () -> assertEquals(0, ledgerRows("coins_ledgers", account), "a disapproval moved no coins"),
                () -> assertPublished(account, before,
                        Map.of("LIFE_MOVEMENT_REVERSED", 1, "LIQUIDATION_REVERSED", 1)));
    }

    // ---- a reversal that runs out of retries -------------------------------------------------

    @Test
    void aReversalThatRanOutOfRetriesOnATechnicalFailureAnswersMotorAndCannotBeReplayed() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", item));
        // The life was lost, so the reversal needs the maximum from Courses, which does not answer.
        when(lifeParameters.prefetched(any())).thenThrow(new LifeParametersUnavailableException());
        Map<String, Integer> before = outboxEventTypes(account);
        int livesBefore = intColumn(account, "current_lives");
        int ledgersBefore = ledgerRows("lives_ledgers", account);
        String eventId = trackEvent(UUID.randomUUID().toString());
        String raw = """
                {"event_id": "%s", "event_type": "CHALLENGE_REVERSED", "event_version": 1,
                 "timestamp": "2026-09-28T12:00:00Z", "producer": "%s", "payload": %s}
                """.formatted(eventId, MOTOR, reversed(completed(account, attempt, "DISAPPROVE", "0", item)));

        assertThrows(RuntimeException.class, () -> dispatcher.dispatch(CHALLENGES_EVENTS, account.partitionKey(),
                raw, TestOrganizations.TEST_ORGANIZATION_ID));
        assertFalse(isRegistered(eventId), "a technical failure registers nothing: it is retried");
        ConsumerRecord<String, String> exhausted = new ConsumerRecord<>(CHALLENGES_EVENTS, 0, 0L,
                account.partitionKey(), raw);
        exhausted.headers().add(OrganizationContext.KAFKA_HEADER,
                TestOrganizations.TEST_ORGANIZATION_ID.getBytes(StandardCharsets.UTF_8));

        dispatcher.onRetriesExhausted(exhausted, new IllegalStateException("retries exhausted"));

        JsonNode answer = mapper.readTree(jdbcTemplate.queryForObject("SELECT payload FROM outbox_events WHERE"
                + " event_type = 'LIQUIDATION_REVERSAL_REJECTED' AND aggregate_id = ? AND partition_key = ?",
                String.class, attempt, account.partitionKey()));
        assertAll(
                () -> assertEquals("TECHNICAL_FAILURE", answer.get("reason").asText()),
                () -> assertEquals(eventId, answer.get("correlation_id").asText()),
                () -> assertTrue(isRegistered(eventId)),
                () -> assertEquals(livesBefore, intColumn(account, "current_lives")),
                () -> assertEquals(1, intColumn(account, "total_lives_lost")),
                () -> assertEquals(ledgersBefore, ledgerRows("lives_ledgers", account)),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "LIFE_REVERSAL")),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_REVERSAL_REJECTED", 1)));

        // The same message again (a replay from the DLT) is dropped: the event_id is registered.
        Map<String, Integer> afterAnswer = outboxEventTypes(account);
        dispatcher.dispatch(CHALLENGES_EVENTS, account.partitionKey(), raw, TestOrganizations.TEST_ORGANIZATION_ID);
        assertPublished(account, afterAnswer, Map.of());
    }

    // ---- the PAR-12 cap ---------------------------------------------------------------------

    @Test
    void aLostLifeNeverComesBackAboveTheMaximumAndTheLivesStillReconcile() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        // The account reconciles only with its INITIAL_CREDIT: the fixture wrote the counter alone.
        writeLivesEntry(account, LifeMovementType.INITIAL_CREDIT, INITIAL_LIVES, INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));
        // The student buys the life back before the teacher reverses the loss: now at the maximum.
        writeLivesEntry(account, LifeMovementType.LIFE_PURCHASE_CREDIT, 1, INITIAL_LIVES);
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = ? WHERE id = ?", INITIAL_LIVES,
                account.id().toString());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "DISAPPROVE", "0", null)));

        Map<String, Object> reversal = jdbcTemplate.queryForMap("SELECT quantity, lives_after FROM lives_ledgers"
                + " WHERE account_id = ? AND movement_type = 'LIFE_REVERSAL'", account.id().toString());
        // The two sums the lives reconciliation compares with the counters of the account.
        long ledgerLives = livesLedger.sumQuantity(account.id());
        long ledgerLost = livesLedger.sumNetLivesLost(account.id());
        assertAll(
                () -> assertEquals(0, ((Number) reversal.get("quantity")).intValue(), "nothing to give back at the maximum"),
                () -> assertEquals(INITIAL_LIVES, ((Number) reversal.get("lives_after")).intValue()),
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"), "never above the maximum"),
                () -> assertEquals(0, intColumn(account, "total_lives_lost"), "the loss is forgotten anyway"),
                () -> assertEquals(intColumn(account, "current_lives"), ledgerLives, "currentLives reconciles"),
                () -> assertEquals(intColumn(account, "total_lives_lost"), ledgerLost, "totalLivesLost reconciles"));
    }

    @Test
    void anAccountAlreadyAboveALoweredMaximumIsLeftAsItWasAndNeverTakenDown() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));
        // Courses lowered the maximum to 2 and the student kept the 4 lives they had stocked.
        CohortLivesStub.answer(lifeParameters, 2, 2);
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = 4 WHERE id = ?", account.id().toString());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "DISAPPROVE", "0", null)));

        assertEquals(0, jdbcTemplate.queryForObject("SELECT quantity FROM lives_ledgers WHERE account_id = ?"
                + " AND movement_type = 'LIFE_REVERSAL'", Integer.class, account.id().toString()));
        assertEquals(4, intColumn(account, "current_lives"), "the stocked lives stay");
        assertEquals(0, intColumn(account, "total_lives_lost"));
    }

    @Test
    void aReversalWithoutALifeToGiveBackDoesNotNeedCourses() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settleApproved(account, "10.00", null);
        // If the reversal asked for the maximum it would fail here: it must not.
        when(lifeParameters.prefetched(any())).thenThrow(new IllegalStateException("no Courses"));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "10.00", null)));

        assertBalance(account, "0.00");
        assertEquals(1, ledgerCount("coins_ledgers", account, "COINS_REVERSAL"));
    }

    @Test
    void aDisapprovedAttemptThatKeptItsLifeDoesNotFailIfCoursesIsDown() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        // The shield absorbs the failure: the life is kept and only the charge of the shield is spent.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", shield));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals("CONSUMED", itemStatus(shield));
        // The handler asks Courses for any disapproval, but there is no life to give back here.
        when(lifeParameters.prefetched(any())).thenThrow(new LifeParametersUnavailableException());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "DISAPPROVE", "0", shield)));

        assertAll(
                () -> assertEquals("AVAILABLE", itemStatus(shield), "the charge of the shield came back"),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "LIFE_REVERSAL")),
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")),
                () -> assertEquals(1, restoredRows(shield)),
                () -> assertEquals(1, outboxEventTypes(account).get("LIQUIDATION_REVERSED")));
    }

    // ---- recovery -------------------------------------------------------------------------

    @Test
    void anApprovedRecoveryTakesItsLifeBack() throws Exception {
        Fixture account = account(0);
        String attempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, attempt, "APPROVED"));
        assertEquals(1, intColumn(account, "current_lives"));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completedRecovery(account, attempt, "APPROVED")));

        assertEquals(0, intColumn(account, "current_lives"));
        assertEquals(0, intColumn(account, "total_lives_lost"), "a recovery is not a loss");
        assertEquals(-1, jdbcTemplate.queryForObject("SELECT quantity FROM lives_ledgers WHERE account_id = ?"
                + " AND movement_type = 'LIFE_REVERSAL'", Integer.class, account.id().toString()));
    }

    @Test
    void takingTheRecoveredLifeBackIsBlockedWhileAHoldNeedsIt() throws Exception {
        Fixture account = account(0);
        String recovery = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, recovery, "APPROVED"));
        reserve(account, UUID.randomUUID().toString()).andExpect(status().isCreated());
        assertEquals(1, intColumn(account, "reserved_lives"));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completedRecovery(account, recovery, "APPROVED")));

        assertAll(
                () -> assertEquals("REVERSAL_BLOCKED_BY_PENDING_HOLDS", reversalRejection(account, recovery)),
                () -> assertEquals(1, intColumn(account, "current_lives")),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "LIFE_REVERSAL")),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_REVERSAL_REJECTED", 1)));
    }

    // ---- all or nothing -------------------------------------------------------------------

    @Test
    void coinsInTheHandsOfAPendingHoldBlockTheWholeReversal() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", item));
        jdbcTemplate.update("UPDATE student_accounts SET reserved_balance = 30.00 WHERE id = ?",
                account.id().toString());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "50.00", item)));

        assertAll(
                () -> assertEquals("REVERSAL_BLOCKED_BY_PENDING_HOLDS", reversalRejection(account, attempt)),
                () -> assertBalance(account, "50.00"),
                () -> assertEquals(0, ledgerCount("coins_ledgers", account, "COINS_REVERSAL")),
                () -> assertEquals("CONSUMED", itemStatus(item)),
                () -> assertEquals(0, restoredRows(item)),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_REVERSAL_REJECTED", 1)));
    }

    @Test
    void aTechnicalFailureAfterTheCoinsWereReversedLeavesNothingBehind() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", item));
        String eventId = trackEvent(UUID.randomUUID().toString());
        String payload = reversed(completed(account, attempt, "APPROVED", "50.00", item));
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("forced after reversing the coins");
        }).when(ledgerReversalSpy).reverseChallengeTransactions(any(), any(), any(), any());
        Map<String, Integer> before = outboxEventTypes(account);

        try {
            assertThrows(IllegalStateException.class, () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR,
                    account, payload, eventId));

            // The coins were really reversed before it failed: nothing of it may survive.
            assertAll(
                    () -> assertBalance(account, "50.00"),
                    () -> assertEquals(0, ledgerCount("coins_ledgers", account, "COINS_REVERSAL")),
                    () -> assertEquals("CONSUMED", itemStatus(item)),
                    () -> assertEquals(0, restoredRows(item)),
                    () -> assertFalse(isRegistered(eventId), "the idempotency row rolls back too"),
                    () -> assertPublished(account, before, Map.of()));
        } finally {
            reset(ledgerReversalSpy);
        }
        deliver(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, payload, eventId);
        assertBalance(account, "0.00");
        assertEquals("AVAILABLE", itemStatus(item));
    }

    // ---- once only -----------------------------------------------------------------------

    @Test
    void anAttemptIsReversedOnlyOnce() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String closure = completed(account, attempt, "APPROVED", "50.00", item);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversed(closure));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversed(closure));

        assertAll(
                () -> assertEquals("ATTEMPT_ALREADY_REVERSED", reversalRejection(account, attempt)),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "COINS_REVERSAL")),
                () -> assertEquals(1, restoredRows(item)),
                () -> assertEquals(1, remainingUses(item)),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_REVERSAL_REJECTED", 1)));
    }

    @Test
    void aRedeliveredReversalNeverProducesASecondEffect() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settleApproved(account, "50.00", null);
        String payload = reversed(completed(account, attempt, "APPROVED", "50.00", null));
        String eventId = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, payload, eventId);
        Map<String, Integer> before = outboxEventTypes(account);

        deliver(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, payload, eventId);

        assertEquals(1, ledgerCount("coins_ledgers", account, "COINS_REVERSAL"));
        assertPublished(account, before, Map.of());
    }

    // ---- what is refused -------------------------------------------------------------------

    @Test
    void anAttemptWithoutAClosureHasNothingToReverse() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "50.00", null)));

        assertEquals("ATTEMPT_NOT_SETTLED", reversalRejection(account, attempt));
    }

    @Test
    void anAbortedAttemptWasNeverSettledEither() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "DISAPPROVE", "0", null)));

        assertEquals("ATTEMPT_NOT_SETTLED", reversalRejection(account, attempt));
        assertEquals(0, ledgerRows("lives_ledgers", account));
    }

    @Test
    void anAttemptThatMovedNothingHasNothingToReverse() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        // A zero-coin approval with a hold: it releases the hold and writes no entry at all.
        String attempt = settleApproved(account, "0", null);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "0", null)));

        assertEquals("NOTHING_TO_REVERSE", reversalRejection(account, attempt));
    }

    @Test
    void whatMotorRepeatsMustBeWhatWasSettled() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", item));

        assertAll(
                () -> assertMismatch(account, attempt, completed(account, attempt, "APPROVED", "60.00", item),
                        "a different amount of coins"),
                () -> assertMismatch(account, attempt, completed(account, attempt, "APPROVED", "50.00", null),
                        "the item that was spent is not listed"),
                () -> assertMismatch(account, attempt, completed(account, attempt, "DISAPPROVE", "0", item),
                        "a different verdict"),
                () -> assertMismatch(account, attempt, completedLlm(account, attempt, "APPROVED", "50.00", item),
                        "a different type of challenge"));
        assertAll(
                () -> assertBalance(account, "50.00"),
                () -> assertEquals("CONSUMED", itemStatus(item)),
                () -> assertEquals(0, ledgerCount("coins_ledgers", account, "COINS_REVERSAL")));
    }

    @Test
    void aFieldOfTheClosureThatIsInvalidIsAMismatchAndLeavesAnAuditLineWithItsName() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settleApproved(account, "50.00", null);
        String broken = completed(account, attempt, "APPROVED", "50.00", null)
                .replace("\"challenge_type\": \"NORMAL\"", "\"challenge_type\": \"BOGUS\"");

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversed(broken));

            List<String> lines = audit.lines("LIQUIDATION_REVERSAL_REJECTED");
            assertEquals(1, lines.size());
            assertEquals("challenge_type", AuditLogCapture.fields(lines.get(0)).get("invalidFields"));
        }

        JsonNode answer = mapper.readTree(jdbcTemplate.queryForObject("SELECT payload FROM outbox_events"
                + " WHERE event_type = 'LIQUIDATION_REVERSAL_REJECTED' AND partition_key = ?", String.class,
                account.partitionKey()));
        assertAll(
                () -> assertEquals("REVERSAL_DATA_MISMATCH", answer.get("reason").asText()),
                () -> assertFalse(answer.has("invalid_fields"), "INVALID_PAYLOAD is not used by the reversal"),
                () -> assertBalance(account, "50.00"));
    }

    @Test
    void theReasonIsMandatoryAndAtMost100Characters() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settleApproved(account, "50.00", null);
        String closure = completed(account, attempt, "APPROVED", "50.00", null);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(closure, null, PROFESSOR_ID, "PROFESSOR"));
        assertEquals("REASON_REQUIRED", reversalRejection(account, attempt));
        deleteReversalAnswers(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(closure, "   ", PROFESSOR_ID, "PROFESSOR"));
        assertEquals("REASON_REQUIRED", reversalRejection(account, attempt));
        deleteReversalAnswers(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(closure, "x".repeat(101), PROFESSOR_ID, "PROFESSOR"));
        assertEquals("REASON_TOO_LONG", reversalRejection(account, attempt));
        assertBalance(account, "50.00");

        // 100 characters is the length of the column of both ledgers: it fits, whole.
        String exact = "y".repeat(100);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(closure, exact, PROFESSOR_ID, "PROFESSOR"));
        assertBalance(account, "0.00");
        assertEquals(exact, jdbcTemplate.queryForObject("SELECT description FROM coins_ledgers WHERE account_id = ?"
                + " AND movement_type = 'COINS_REVERSAL'", String.class, account.id().toString()),
                "the reason is stored whole, never truncated");
    }

    @Test
    void onlyAProfessorOrAnAdministratorWithAValidIdMayAsk() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settleApproved(account, "50.00", null);
        String closure = completed(account, attempt, "APPROVED", "50.00", null);

        assertAll(
                () -> assertUnauthorized(account, attempt, reversed(closure, REASON, PROFESSOR_ID, "STUDENT")),
                () -> assertUnauthorized(account, attempt, reversed(closure, REASON, PROFESSOR_ID, null)),
                () -> assertUnauthorized(account, attempt, reversed(closure, REASON, "not-a-uuid", "PROFESSOR")),
                () -> assertUnauthorized(account, attempt, reversed(closure, REASON, null, "PROFESSOR")));
        assertBalance(account, "50.00");
    }

    @Test
    void anAccountThatWasDeactivatedIsRejectedAsInactive() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settleApproved(account, "50.00", null);
        deactivate(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "50.00", null)));

        assertEquals("ACCOUNT_INACTIVE", reversalRejection(account, attempt));
        assertBalance(account, "50.00");
    }

    @Test
    void anUnknownAccountIsRejectedAsNotFound() throws Exception {
        Fixture ghost = new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String attempt = UUID.randomUUID().toString();
        try {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, ghost,
                    reversed(completed(ghost, attempt, "APPROVED", "50.00", null)));

            assertEquals("ACCOUNT_NOT_FOUND", reversalRejection(ghost, attempt));
        } finally {
            deleteOutboxOf(ghost);
        }
    }

    @Test
    void aRevokedItemDoesNotGetItsChargeBackButTheCoinsDo() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account, TWO_CHARGE_ITEM, InventoryItemFixtures.BOOST_COINS,
                InventoryItemFixtures.BOOST_COINS_EFFECT);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", item));
        assertEquals("EQUIPPED", itemStatus(item));
        assertEquals(1, remainingUses(item));
        jdbcTemplate.update("UPDATE inventory_items SET status = 'REVOKED', equipped_row = NULL WHERE id = ?", item.toString());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "50.00", item)));

        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertEquals("REVOKED", itemStatus(item), "terminal"),
                () -> assertEquals(1, remainingUses(item), "no charge comes back"),
                () -> assertEquals(0, restoredRows(item)));
    }

    @Test
    void anAttemptWhoseOnlySpentChargeIsOfARevokedItemHasNothingToReverse() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account, TWO_CHARGE_ITEM, InventoryItemFixtures.BOOST_COINS,
                InventoryItemFixtures.BOOST_COINS_EFFECT);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        // A zero-coin approval spends the charge and credits nothing.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "0", item));
        jdbcTemplate.update("UPDATE inventory_items SET status = 'REVOKED', equipped_row = NULL WHERE id = ?", item.toString());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "0", item)));

        assertAll(
                () -> assertEquals("NOTHING_TO_REVERSE", reversalRejection(account, attempt)),
                () -> assertEquals(0, restoredRows(item)),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_REVERSAL_REJECTED", 1)));
    }

    // ---- helpers ---------------------------------------------------------------------------

    /** Reserves an attempt and closes it approved; returns the attempt. */
    private String settleApproved(Fixture account, String coins, UUID item) throws Exception {
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", coins, item));
        return attempt;
    }

    /** The closure of Motor, repeated, with the reason and who asks (a professor, with a valid reason). */
    private static String reversed(String closure) {
        return reversed(closure, REASON, PROFESSOR_ID, "PROFESSOR");
    }

    /** Adds the three fields of a CHALLENGE_REVERSED to the closure; a null leaves the field out. */
    private static String reversed(String closure, String reason, String requestedBy, String role) {
        StringBuilder extra = new StringBuilder();
        if (reason != null) {
            extra.append(", \"reason\": \"").append(reason).append('"');
        }
        if (requestedBy != null) {
            extra.append(", \"requested_by\": \"").append(requestedBy).append('"');
        }
        if (role != null) {
            extra.append(", \"requested_by_role\": \"").append(role).append('"');
        }
        int end = closure.lastIndexOf('}');
        return closure.substring(0, end) + extra + "}";
    }

    /** The reason of the only LIQUIDATION_REVERSAL_REJECTED the account has, deleting it after reading. */
    private String reversalRejection(Fixture account, String attempt) throws Exception {
        List<String> payloads = jdbcTemplate.queryForList("SELECT payload FROM outbox_events WHERE event_type ="
                        + " 'LIQUIDATION_REVERSAL_REJECTED' AND aggregate_id = ? AND partition_key = ?",
                String.class, attempt, account.partitionKey());
        assertEquals(1, payloads.size(), "LIQUIDATION_REVERSAL_REJECTED rows of the attempt");
        return mapper.readTree(payloads.get(0)).get("reason").asText();
    }

    private void deleteReversalAnswers(Fixture account) {
        jdbcTemplate.update("DELETE FROM outbox_events WHERE partition_key = ? AND event_type ="
                + " 'LIQUIDATION_REVERSAL_REJECTED'", account.partitionKey());
    }

    private void assertMismatch(Fixture account, String attempt, String closure, String what) throws Exception {
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversed(closure));
        assertEquals("REVERSAL_DATA_MISMATCH", reversalRejection(account, attempt), what);
        deleteReversalAnswers(account);
    }

    private void assertUnauthorized(Fixture account, String attempt, String payload) throws Exception {
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, payload);
        assertEquals("UNAUTHORIZED_ACTOR", reversalRejection(account, attempt));
        deleteReversalAnswers(account);
    }

    private int restoredRows(UUID item) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_item_transitions WHERE item_id = ?"
                + " AND transition_type = 'CHARGE_RESTORED'", Integer.class, item.toString());
    }

    /** Writes an entry to the lives ledger by the real writer; the counters are the test's own business. */
    private void writeLivesEntry(Fixture account, LifeMovementType type, int delta, int livesAfter) {
        transactionTemplate.executeWithoutResult(status -> livesLedgerWriter.recordCreditEntry(account.id(), delta,
                livesAfter, type, UUID.randomUUID().toString(), SystemActor.SYSTEM_USER_ID));
    }

    // #585: Motor repeats the closure with its bonuses, and both entries come back.
    @Test
    void anApprovedAttemptWithBonusesGivesBackTheCreditAndTheBonus() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String closure = withBonuses(completed(account, attempt, "APPROVED", "214.00", null), "114.00");
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        assertBalance(account, "214.00");
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversed(closure),
                UUID.randomUUID().toString());

        List<Map<String, Object>> reversals = jdbcTemplate.queryForList("SELECT r.amount, o.movement_type "
                + "FROM coins_ledgers r JOIN coins_ledgers o ON o.id = r.reversion_of_id "
                + "WHERE r.account_id = ? AND r.movement_type = 'COINS_REVERSAL' ORDER BY r.amount",
                account.id().toString());
        assertAll(
                () -> assertEquals(2, reversals.size(), "one reversal per entry"),
                () -> assertEquals(0, new BigDecimal("-114.00").compareTo((BigDecimal) reversals.get(0).get("amount"))),
                () -> assertEquals("CHALLENGE_BONUS_CREDIT", reversals.get(0).get("movement_type")),
                () -> assertEquals(0, new BigDecimal("-100.00").compareTo((BigDecimal) reversals.get(1).get("amount"))),
                () -> assertEquals("CHALLENGE_CREDIT", reversals.get(1).get("movement_type")),
                () -> assertBalance(account, "0.00"),
                () -> assertPublished(account, before, Map.of("MOVEMENT_REVERSED", 2, "LIQUIDATION_REVERSED", 1)));
    }

    @Test
    void aReversalThatRepeatsADifferentTotalThanTheCreditAndTheBonusIsRefused() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                withBonuses(completed(account, attempt, "APPROVED", "214.00", null), "114.00"));

        // Motor repeats only the credit: the ledger holds the credit and the bonus, 214.00 in all.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversed(completed(account, attempt, "APPROVED", "100.00", null)), UUID.randomUUID().toString());

        assertAll(
                () -> assertEquals(0, ledgerCount("coins_ledgers", account, "COINS_REVERSAL")),
                () -> assertBalance(account, "214.00"));
    }
}
