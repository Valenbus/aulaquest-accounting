package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What the flow rejects or discards, against the real database: each business rejection ends
 * as a LIQUIDATION_REJECTED in the outbox and leaves every table untouched, a redelivered
 * eventId never produces a second effect, a second closure of the same attempt with another
 * eventId is rejected by challenge_settlements according to how the first one ended, an abort
 * that has nothing to release only answers LIQUIDATION_APPLIED, and a malformed or foreign
 * event changes nothing.
 */
class ChallengeSettlementRejectionsMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    @Autowired
    private MeterRegistry meters;

    // ---- business rejections ---------------------------------------------------------------

    // Scenario 40, with the deactivation simulated (see deactivate()).
    @Test
    void anAccountDeactivatedAfterTheReservationIsRejectedWithoutChangingAnything() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        // Only is_active is cleared: the PENDING hold and its reserved life stay. The real deactivation releases
        // the holds and zeroes reservedLives, so this checks the rejection defensively; redo it with the real
        // deactivation once AccountCoinReservationsPort exists.
        deactivate(account);
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", item));

        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("RESERVED", itemStatus(item));
        assertEquals("ACCOUNT_INACTIVE", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // The account is validated right after it is locked, so a disapproval is rejected for the account and never
    // reaches the hold, the life or the items.
    @Test
    void aDisapprovedAttemptOfAnInactiveAccountIsRejectedAsAccountInactive() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        deactivate(account);
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));

        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("ACCOUNT_INACTIVE", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // A disapproved recovery challenge changes nothing, but it still needs an active account, like the other branches.
    @Test
    void aDisapprovedRecoveryChallengeOfAnInactiveAccountIsRejectedAsAccountInactive() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        deactivate(account);
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, attempt, "DISAPPROVE"));

        assertEquals("ACCOUNT_INACTIVE", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    /**
     * A missing or null amount inside resources does not break the message, so the shapes end the same way: a
     * business rejection, not a malformed event. A zero amount is not one of them: it settles (see below).
     * The account has an equipped item so that the rejection also shows it stays reserved. Scenario 45. A missing resources block is a different reason: see
     * aNormalAttemptWithoutResourcesIsRejectedAsInvalidPayloadAndChangesNothing.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("approvedAttemptsWithAnInvalidAmountOfCoins")
    void anApprovedAttemptWithAnInvalidAmountOfCoinsIsRejectedWithoutChangingAnything(String shape,
                                                                                    PayloadOf payloadOf)
            throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        String eventId = UUID.randomUUID().toString();
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payloadOf.build(account, attempt, item),
                eventId);

        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("RESERVED", itemStatus(item));
        assertEquals("INVALID_COINS_AWARDED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
        assertRegistered(eventId, "CHALLENGE_COMPLETED");
    }

    /** The payload of the completed event for one shape of invalid amount. */
    @FunctionalInterface
    private interface PayloadOf {

        String build(Fixture account, String attempt, UUID item);
    }

    private static Stream<Arguments> approvedAttemptsWithAnInvalidAmountOfCoins() {
        return Stream.of(
                Arguments.of("coins null",
                        (PayloadOf) (account, attempt, item) -> completed(account, attempt, "APPROVED", "null", item)),
                Arguments.of("negative coins",
                        (PayloadOf) (account, attempt, item) -> completed(account, attempt, "APPROVED", "-5.00", item)),
                Arguments.of("negative one cent",
                        (PayloadOf) (account, attempt, item) -> completed(account, attempt, "APPROVED", "-0.01", item)),
                // resources is there but carries no coins.
                Arguments.of("resources without coins", (PayloadOf) (account, attempt, item) -> """
                        {"id_user": "%s", "id_course": "%s", "id_attempt": "%s", "challenge_type": "NORMAL",
                         "resources": {"active_item": []}, "result": {"status": "APPROVED"}}
                        """.formatted(account.student(), account.course(), attempt)));
    }

    /**
     * Without the resources block nothing can be settled, so Motor is told with a rejection, not with the DLT.
     * The disapproved shape is the one that matters: it has no amount to reject on and would otherwise spend the
     * life and give the used item back as if it had not been used. It is detected before the database, so the
     * idempotency is registered and there is nothing to roll back.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"APPROVED", "DISAPPROVE"})
    void aNormalAttemptWithoutResourcesIsRejectedAsInvalidPayloadAndChangesNothing(String verdict)
            throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String payload = """
                {"id_user": "%s", "id_course": "%s", "id_attempt": "%s", "challenge_type": "NORMAL",
                 "result": {"status": "%s"}}
                """.formatted(account.student(), account.course(), attempt, verdict);
        String eventId = UUID.randomUUID().toString();
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);
        // The same event delivered again is a duplicate: it must not publish a second rejection.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);

        assertTrue(isRegistered(eventId), "the rejection resolves the message: it is registered and confirmed");
        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("RESERVED", itemStatus(item));
        JsonNode rejection = rejectionPayload(account, attempt);
        assertEquals("INVALID_PAYLOAD", rejection.get("reason").asText());
        assertEquals(eventId, rejection.get("correlation_id").asText());
        assertEquals(1, rejection.get("invalid_fields").size());
        assertEquals("resources", rejection.get("invalid_fields").get(0).asText());
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // The payload is checked before the account: a payload without resources for an account that does not exist
    // is told about its payload first, and the account only when Motor sends it right.
    @Test
    void anInvalidPayloadIsReportedBeforeAnUnknownAccount() throws Exception {
        Fixture ghost = new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String attempt = UUID.randomUUID().toString();
        String payload = """
                {"id_user": "%s", "id_course": "%s", "id_attempt": "%s", "challenge_type": "NORMAL",
                 "result": {"status": "APPROVED"}}
                """.formatted(ghost.student(), ghost.course(), attempt);
        try {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, ghost, payload);

            assertEquals("INVALID_PAYLOAD", rejectionReason(ghost, attempt));
        } finally {
            deleteOutboxOf(ghost);
        }
    }

    // Same order for an inactive account: the payload is told about first, and nothing is read from the account.
    @Test
    void anInvalidPayloadIsReportedBeforeAnInactiveAccount() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        deactivate(account);
        Map<String, Integer> before = outboxEventTypes(account);
        String payload = """
                {"id_user": "%s", "id_course": "%s", "id_attempt": "%s", "challenge_type": "NORMAL",
                 "result": {"status": "APPROVED"}}
                """.formatted(account.student(), account.course(), attempt);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload);

        assertEquals("INVALID_PAYLOAD", rejectionReason(account, attempt));
        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals("RESERVED", itemStatus(item));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // A completed attempt with no hold is one that started without a life at stake: it is settled, not rejected.
    @Test
    void anApprovedAttemptThatWasNeverReservedIsSettledWithoutALifeAndNotRejected() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();

        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, holdCount(account));
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "50.00");
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "LIQUIDATION_APPLIED", 1));
    }

    @Test
    void aSecondCompletedEventForAnAlreadySettledAttemptIsRejectedAsAlreadySettledWithoutDuplicatingEffects()
            throws Exception {
        // Fixes the result; the other tests of the class prove the registry runs first.
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        Map<String, Integer> before = outboxEventTypes(account);

        // A new eventId for the same attempt: not a redelivery, so idempotency does not absorb it.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "50.00");
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // Without a hold the registry rejects it before the coins credit, whose guard stays as a second defense.
    @Test
    void aSecondCompletedEventForAnAttemptWithoutAHoldIsRejectedAsAlreadySettledWithoutADoubleCredit()
            throws Exception {
        // Fixes the result; the other tests of the class prove the registry runs first.
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        Map<String, Integer> before = outboxEventTypes(account);

        // A new eventId for the same attempt: not a redelivery, so idempotency does not absorb it.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        assertEquals(0, holdCount(account));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "50.00");
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // A disapproved attempt leaves no coins credit: the registry rejects it before the hold is resolved again.
    @Test
    void aSecondDisapprovedEventForAnAlreadySettledAttemptIsRejectedAsAlreadySettledAndSpendsNoSecondLife()
            throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));

        assertEquals("COMMITTED", holdStatus(account, attempt));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertEquals(1, intColumn(account, "total_lives_lost"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // The registry is checked right after the lock, before the hold: the reason tells the attempt was aborted, not
    // that its hold is no longer PENDING. LIFE_HOLD_INVALID_STATE stays only as a backup defense.
    @Test
    void aCompletedEventAfterAnAbortWithAHoldIsRejectedAsAlreadyAborted() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));
        String itemAfterAbort = itemStatus(item);
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", item));

        assertEquals("CHALLENGE_ABORTED", holdReleaseReason(account, attempt));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "0");
        assertEquals(itemAfterAbort, itemStatus(item));
        assertEquals("ABORTED", settlementClosureType(account, attempt));
        assertEquals("ATTEMPT_ALREADY_ABORTED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // Without a hold nothing used to remember the abort, so an approval after it credited the coins.
    @Test
    void anApprovedEventAfterAnAbortWithoutAHoldIsRejectedAsAlreadyAbortedAndCreditsNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));
        String itemAfterAbort = itemStatus(item);
        int usesAfterAbort = remainingUses(item);
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", item));

        assertEquals(0, holdCount(account));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "0");
        assertEquals(itemAfterAbort, itemStatus(item));
        assertEquals(usesAfterAbort, remainingUses(item));
        assertEquals("ABORTED", settlementClosureType(account, attempt));
        assertEquals("ATTEMPT_ALREADY_ABORTED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // A rejected closure rolls back with its transaction, row of the registry included: Motor can send it again,
    // corrected, with another eventId.
    @Test
    void aRejectedClosureLeavesNoRowSoAnotherEventIdOfTheSameAttemptIsSettled() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "-5.00", null));
        assertEquals("INVALID_COINS_AWARDED", rejectionReason(account, attempt));
        assertEquals(0, settlementRows(account, attempt));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertBalance(account, "50.00");
        assertEquals("COMPLETED", settlementClosureType(account, attempt));
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // Without a hold and without coins: the registry rejects it, and the consumed item stays as it was.
    @Test
    void aSecondDisapprovedEventForAnAttemptWithoutAHoldAndWithAConsumedItemIsRejectedAsAlreadySettled()
            throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", item));
        assertEquals("CONSUMED", itemStatus(item));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", item));

        assertEquals("CONSUMED", itemStatus(item));
        assertEquals(0, remainingUses(item));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // With no hold, no coins and no consumed item, only the registry remembers the first closure.
    @Test
    void aSecondDisapprovedEventForAnAttemptWithoutAnyTraceIsRejectedAsAlreadySettled() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));

        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals("COMPLETED", settlementClosureType(account, attempt));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // A second closure of an approved LLM with a consumed item is rejected by the registry, as any other one.
    @Test
    void aSecondApprovedLlmEventForAnAttemptWithAConsumedItemIsRejectedAsAlreadySettled() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedLlm(account, attempt, "APPROVED", "0", item));
        assertEquals("CONSUMED", itemStatus(item));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedLlm(account, attempt, "APPROVED", "0", item));

        assertEquals("CONSUMED", itemStatus(item));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // An approved LLM never credits coins, so with no hold and no consumed item only the registry remembers it.
    @Test
    void aSecondApprovedLlmEventForAnAttemptWithoutAnyTraceIsRejectedAsAlreadySettled() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedLlm(account, attempt, "APPROVED", "0", null));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedLlm(account, attempt, "APPROVED", "0", null));

        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals("COMPLETED", settlementClosureType(account, attempt));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    @Test
    void anUnknownAccountIsRejectedAsAccountNotFound() throws Exception {
        Fixture ghost = new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String attempt = UUID.randomUUID().toString();
        Map<String, Integer> before = outboxEventTypes(ghost);
        try {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, ghost,
                    completed(ghost, attempt, "APPROVED", "50.00", null));

            assertEquals("ACCOUNT_NOT_FOUND", rejectionReason(ghost, attempt));
            assertPublished(ghost, before, Map.of("LIQUIDATION_REJECTED", 1));
        } finally {
            // There is no account to clean through, so the rejection is deleted here.
            deleteOutboxOf(ghost);
        }
    }

    // ---- redelivery ------------------------------------------------------------------------

    // Scenario 38, through the common dispatcher. The real-broker version (a
    // duplicate publication) is ChallengeSettlementKafkaMySqlIntegrationTest.
    @Test
    void aRedeliveredCompletedEventNeverProducesASecondEffect() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = UUID.randomUUID().toString();
        String payload = completed(account, attempt, "APPROVED", "50.00", item);

        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertBalance(account, "50.00");
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("CONSUMED", itemStatus(item));
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // Scenario 38, through the common dispatcher. The real-broker version (a
    // duplicate publication) is ChallengeSettlementKafkaMySqlIntegrationTest.
    @Test
    void aRedeliveredDisapprovedEventNeverSpendsASecondLife() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = UUID.randomUUID().toString();
        String payload = completed(account, attempt, "DISAPPROVE", "0", null);

        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);

        assertEquals("COMMITTED", holdStatus(account, attempt));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertEquals(1, intColumn(account, "total_lives_lost"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertPublished(account, before, Map.of("LIFE_DEBITED", 1, "LIQUIDATION_APPLIED", 1));
    }

    @Test
    void aRedeliveredRejectionIsNotPublishedTwice() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        String eventId = UUID.randomUUID().toString();
        String payload = completed(account, attempt, "APPROVED", "-5.00", null);

        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);

        assertEquals("INVALID_COINS_AWARDED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // ---- an approved NORMAL with coins = 0 ---------------------------------------------------

    // Motor lets the teacher configure 0 coins: a valid value, settled like an approved LLM (no credit at all).
    @Test
    void anApprovedNormalWithZeroCoinsAndALifeAtStakeSettlesWithoutCrediting() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID listed = buyAndEquipItem(account);
        // Another effect: only one item per effect is reserved.
        UUID unlisted = buyAndEquipItem(account, "BOOST_XP", "BOOST_XP");
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);
        double creditsBefore = coinsCredits();

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "0", listed));

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CHALLENGE_APPROVED", holdReleaseReason(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals("CONSUMED", itemStatus(listed));
        assertEquals("EQUIPPED", itemStatus(unlisted));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "0.00");
        assertEquals(creditsBefore, coinsCredits());
        assertEquals("COMPLETED", settlementClosureType(account, attempt));
        assertPublished(account, before, Map.of("ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    @Test
    void anApprovedNormalWithZeroCoinsAndNoLifeAtStakeSettlesWithoutCrediting() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);
        double creditsBefore = coinsCredits();

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "0", item));

        assertEquals(0, holdCount(account));
        assertEquals("CONSUMED", itemStatus(item));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "0.00");
        assertEquals(creditsBefore, coinsCredits());
        assertPublished(account, before, Map.of("ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // With no credit the coins guard cannot see the first closure: challenge_settlements stops the second.
    @Test
    void aSecondClosureOfAnApprovedNormalWithZeroCoinsIsRejectedAsAlreadySettled() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "0", null));
        assertEquals(1, settlementRows(account, attempt));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "0", null));

        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertEquals(1, settlementRows(account, attempt));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    private double coinsCredits() {
        return meters.find("accounting.coins.credit").counters().stream().mapToDouble(Counter::count).sum();
    }

    // ---- aborts that have nothing to release -------------------------------------------------

    @Test
    void anAbortedAttemptThatWasNeverReservedChangesNothingAndIsNotRejected() throws Exception {
        Fixture account = account(INITIAL_LIVES);

        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account,
                aborted(account, UUID.randomUUID().toString()));

        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(0, holdCount(account));
        assertPublished(account, before, Map.of("LIQUIDATION_APPLIED", 1));
    }

    // ---- a second closure after an abort, or a late abort (challenge_settlements) ------------

    // The reason tells how the first closure ended: the attempt was settled, not aborted.
    @Test
    void anAbortedEventForAnAlreadySettledAttemptIsRejectedAsAlreadySettled() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));

        // The settled hold keeps its own release reason: the abort did not release it again.
        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CHALLENGE_APPROVED", holdReleaseReason(account, attempt));
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "50.00");
        assertEquals("COMPLETED", settlementClosureType(account, attempt));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    @Test
    void aSecondAbortedEventWithAnotherEventIdIsRejectedAsAlreadyAbortedAndReleasesOnlyOnce() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CHALLENGE_ABORTED", holdReleaseReason(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(1, settlementRows(account, attempt));
        assertEquals("ABORTED", settlementClosureType(account, attempt));
        assertEquals("ATTEMPT_ALREADY_ABORTED", rejectionReason(account, attempt));
        assertPublished(account, before,
                Map.of("LIFE_HOLD_RELEASED", 1, "LIQUIDATION_APPLIED", 1, "LIQUIDATION_REJECTED", 1));
    }

    @Test
    void aRedeliveredAbortedEventReleasesTheHoldOnlyOnce() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = UUID.randomUUID().toString();
        String payload = aborted(account, attempt);

        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, payload, eventId);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, payload, eventId);

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CHALLENGE_ABORTED", holdReleaseReason(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertPublished(account, before, Map.of("LIFE_HOLD_RELEASED", 1, "LIQUIDATION_APPLIED", 1));
    }

    @Test
    void anAbortedEventOfAnUnknownAccountIsRejectedAsAccountNotFound() throws Exception {
        Fixture ghost = new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String attempt = UUID.randomUUID().toString();
        Map<String, Integer> before = outboxEventTypes(ghost);
        try {
            // Like a settlement: a rejection that resolves the message, not a failure to retry until the DLT.
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, ghost, aborted(ghost, attempt));

            assertEquals("ACCOUNT_NOT_FOUND", rejectionReason(ghost, attempt));
            assertPublished(ghost, before, Map.of("LIQUIDATION_REJECTED", 1));
        } finally {
            deleteOutboxOf(ghost);
        }
    }

    @Test
    void anAbortedEventOfAnInactiveAccountIsRejectedAndReleasesNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        // Only is_active is cleared, so the PENDING hold and the reserved item stay: the rejection must leave them.
        deactivate(account);
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));

        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals("RESERVED", itemStatus(item));
        assertEquals("ACCOUNT_INACTIVE", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    @Test
    void aRedeliveredRejectedAbortIsNotPublishedTwice() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        String eventId = UUID.randomUUID().toString();
        String payload = aborted(account, attempt);
        deactivate(account);
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, payload, eventId);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, payload, eventId);

        assertEquals("ACCOUNT_INACTIVE", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // ---- malformed and foreign events --------------------------------------------------------

    /**
     * A field of Motor that is wrong is Motor's error: it is told with a rejection, not with the DLT. Every
     * invalid field goes in one rejection, in the fixed order. Here two things are wrong at once: the verdict
     * is missing and the items are not UUIDs (the amount is not checked without a verdict).
     */
    @Test
    void aCompletedEventWithSeveralInvalidFieldsIsRejectedOnceWithAllOfThemAndChangesNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String payload = """
                {"id_user": "%s", "id_course": "%s", "id_attempt": "%s", "challenge_type": "NORMAL",
                 "resources": {"coins": "50.00", "active_item": ["not-a-uuid", 7]}}
                """.formatted(account.student(), account.course(), attempt);
        String eventId = UUID.randomUUID().toString();
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);
        // The same event delivered again is a duplicate: it must not publish a second rejection.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);

        assertTrue(isRegistered(eventId), "the rejection resolves the message: it is registered and confirmed");
        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("RESERVED", itemStatus(item));
        JsonNode rejection = rejectionPayload(account, attempt);
        assertEquals("INVALID_PAYLOAD", rejection.get("reason").asText());
        assertEquals(eventId, rejection.get("correlation_id").asText());
        assertEquals(2, rejection.get("invalid_fields").size());
        assertEquals("result.status", rejection.get("invalid_fields").get(0).asText());
        assertEquals("resources.active_item", rejection.get("invalid_fields").get(1).asText());
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // Without a valid type nobody knows whether resources is needed, so only the type is told to Motor.
    @Test
    void anUnknownChallengeTypeIsRejectedAloneWithoutDemandingResources() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String payload = """
                {"id_user": "%s", "id_course": "%s", "id_attempt": "%s", "challenge_type": "RARO",
                 "result": {"status": "APPROVED"}}
                """.formatted(account.student(), account.course(), attempt);
        String eventId = UUID.randomUUID().toString();
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);

        assertTrue(isRegistered(eventId));
        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        JsonNode rejection = rejectionPayload(account, attempt);
        assertEquals("INVALID_PAYLOAD", rejection.get("reason").asText());
        assertEquals(1, rejection.get("invalid_fields").size());
        assertEquals("challenge_type", rejection.get("invalid_fields").get(0).asText());
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    // An approved attempt with an amount that is not a number is rejected with it, and with the bad items too.
    @Test
    void anApprovedEventWithABadAmountAndBadItemsIsRejectedWithBothInOrder() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String payload = """
                {"id_user": "%s", "id_course": "%s", "id_attempt": "%s", "challenge_type": "NORMAL",
                 "resources": {"coins": "50.00", "active_item": [null]}, "result": {"status": "APPROVED"}}
                """.formatted(account.student(), account.course(), attempt);
        String eventId = UUID.randomUUID().toString();
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);

        assertTrue(isRegistered(eventId));
        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        JsonNode rejection = rejectionPayload(account, attempt);
        assertEquals("INVALID_PAYLOAD", rejection.get("reason").asText());
        assertEquals("resources.coins", rejection.get("invalid_fields").get(0).asText());
        assertEquals("resources.active_item", rejection.get("invalid_fields").get(1).asText());
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    @Test
    void aCompletedEventWithoutTheAttemptIdIsMalformedAndChangesNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String payload = """
                {"id_user": "%s", "id_course": "%s", "challenge_type": "NORMAL",
                 "resources": {"coins": 50.00, "active_item": []}, "result": {"status": "APPROVED"}}
                """.formatted(account.student(), account.course());

        String eventId = UUID.randomUUID().toString();
        Map<String, Integer> before = outboxEventTypes(account);

        assertThrows(MalformedInboundEventException.class, () -> dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED",
                MOTOR, account, payload, eventId));

        assertFalse(isRegistered(eventId), "a malformed event is not registered: the consumer sends it to the DLT");
        assertEquals("PENDING", holdStatus(account, attempt));
        assertPublished(account, before, Map.of());
    }

    @Test
    void aForeignEventTypeOnTheChallengesTopicIsIgnored() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        String eventId = trackEvent(UUID.randomUUID().toString());

        Map<String, Integer> before = outboxEventTypes(account);

        // Other teams publish their own types on this topic: Accounting ignores them without failing.
        deliver(CHALLENGES_EVENTS, "CHALLENGE_CORRECTED", MOTOR, account, "{\"anything\": true}", eventId);

        assertFalse(isRegistered(eventId), "an event type Accounting does not handle is not registered");
        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertPublished(account, before, Map.of());
    }
}
