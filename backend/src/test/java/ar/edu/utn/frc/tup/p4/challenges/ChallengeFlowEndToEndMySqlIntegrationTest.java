package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The paths that work, from start to end of a challenge: Motor reserves, then settles
 * (approved, with shield, disapproved), aborts, or closes a recovery challenge. Besides the
 * tables, each flow checks the events it published in the outbox: the exact set, not only the ones expected,
 * so an event the flow starts publishing without anybody noticing makes the test fail. The rejections are in
 * {@link ChallengeSettlementRejectionsMySqlIntegrationTest}, the HTTP rejections of the
 * reservation in {@link ChallengeReservationEndpointMySqlIntegrationTest} and the forced
 * failures and races in {@link ChallengeSettlementAtomicityMySqlIntegrationTest}.
 */
class ChallengeFlowEndToEndMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    @Autowired
    private ChallengeReservationService reservationService;

    // ---- start of the challenge ------------------------------------------------------------

    @Test
    void startingAChallengeReservesTheLifeAndTheEquippedItem() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        Map<String, Integer> before = outboxEventTypes(account);

        reserve(account, attempt)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.challenge_id").value(attempt))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(item.toString()));

        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals("RESERVED", itemStatus(item));
        // Reserving moves nothing in the ledgers: it publishes no event at all.
        assertPublished(account, before, Map.of());
    }

    @Test
    void livesOfOpenAttemptsAreNotAvailableForNewOnes() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String first = UUID.randomUUID().toString();
        reserve(account, first).andExpect(status().isCreated());
        reserve(account, UUID.randomUUID().toString()).andExpect(status().isCreated());
        reserve(account, UUID.randomUUID().toString()).andExpect(status().isCreated());
        assertEquals(INITIAL_LIVES, intColumn(account, "reserved_lives"));

        String fourth = UUID.randomUUID().toString();
        reserve(account, fourth)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("INSUFFICIENT_LIVES"));
        assertEquals(INITIAL_LIVES, holdCount(account));

        // Settling one attempt frees its life, so the same request is now accepted.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, first, "APPROVED", "10.00", null));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "reserved_lives"));
        reserve(account, fourth).andExpect(status().isCreated());
        assertEquals(INITIAL_LIVES, intColumn(account, "reserved_lives"));
    }

    // ---- settlement and abort ----------------------------------------------------------------

    // Scenario 34.
    @Test
    void anApprovedAttemptCreditsTheCoinsFreesTheLifeAndConsumesTheItem() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", item));

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CHALLENGE_APPROVED", holdReleaseReason(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertBalance(account, "50.00");
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("CONSUMED", itemStatus(item));
        // The approval publishes the coins credit and the consumed item; releasing the hold publishes nothing.
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    /**
     * The content of the credit, not only its count: amount, balance after, and the attempt as source. The
     * account starts with 100.00 written on the row and the credit is 37.50, so that no value matches by chance.
     * That start has no ledger entry, so this account would not reconcile; the reconciliation is off here.
     */
    @Test
    void anApprovedAttemptWritesTheCreditEntryAndItsEventWithTheAttemptAsSource() throws Exception {
        Fixture account = account(INITIAL_LIVES, "100.00");
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "37.50", null));

        Map<String, Object> entry = jdbcTemplate.queryForMap("SELECT id, amount, balance_after, movement_type, "
                + "source_reference_id, reversion_of_id, performed_by_actor_id, performed_by_actor_role "
                + "FROM coins_ledgers WHERE account_id = ?", account.id().toString());
        JsonNode payload = outboxPayload(account, "BALANCE_CREDITED");
        Set<String> keys = new TreeSet<>();
        payload.fieldNames().forEachRemaining(keys::add);
        Map<String, Object> event = jdbcTemplate.queryForMap("SELECT aggregate_type, aggregate_id, partition_key "
                + "FROM outbox_events WHERE partition_key = ? AND event_type = 'BALANCE_CREDITED'",
                account.partitionKey());
        assertAll(
                () -> assertEquals(1, ledgerRows("coins_ledgers", account), "only the credit of the attempt"),
                () -> assertEquals(0, new BigDecimal("37.50").compareTo((BigDecimal) entry.get("amount"))),
                () -> assertEquals(0, new BigDecimal("137.50").compareTo((BigDecimal) entry.get("balance_after"))),
                () -> assertEquals("CHALLENGE_CREDIT", entry.get("movement_type")),
                () -> assertEquals(attempt, entry.get("source_reference_id")),
                () -> assertNull(entry.get("reversion_of_id")),
                () -> assertNull(entry.get("performed_by_actor_id")),
                () -> assertNull(entry.get("performed_by_actor_role")),
                () -> assertBalance(account, "137.50"),
                () -> assertEquals(Set.of("account_id", "student_id", "course_id", "ledger_entry_id", "amount",
                        "total_balance", "movement_type", "source_reference_id", "description",
                        "created_datetime"), keys),
                () -> assertEquals(account.id().toString(), payload.get("account_id").asText()),
                () -> assertEquals(account.student(), payload.get("student_id").asText()),
                () -> assertEquals(account.course(), payload.get("course_id").asText()),
                () -> assertEquals(entry.get("id").toString(), payload.get("ledger_entry_id").asText()),
                () -> assertEquals(0, new BigDecimal("37.50").compareTo(payload.get("amount").decimalValue())),
                () -> assertEquals(0, new BigDecimal("137.50").compareTo(payload.get("total_balance").decimalValue())),
                () -> assertEquals("CHALLENGE_CREDIT", payload.get("movement_type").asText()),
                () -> assertEquals(attempt, payload.get("source_reference_id").asText()),
                () -> assertEquals("COINS_LEDGER", event.get("aggregate_type")),
                () -> assertEquals(account.id().toString(), event.get("aggregate_id")),
                () -> assertEquals(account.partitionKey(), event.get("partition_key")));
    }

    @Test
    void anApprovedAttemptConsumesTheUsedItemAndReturnsTheOtherOne() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID used = buyAndEquipItem(account);
        UUID unused = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(2));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", used));

        // The shield was reserved but Motor did not report it as used: no shield protection applies.
        assertEquals("CHALLENGE_APPROVED", holdReleaseReason(account, attempt));
        assertEquals("CONSUMED", itemStatus(used));
        assertEquals("EQUIPPED", itemStatus(unused));
        assertNull(reservedChallengeId(unused));
        // Only the used item is consumed: the returned one publishes nothing.
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    @Test
    void anApprovedAttemptWithoutEquippedItemsReservesNoItemAndStillCreditsTheCoins() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items").isEmpty());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CHALLENGE_APPROVED", holdReleaseReason(account, attempt));
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // Scenario 35. The shield acts only on a disapproved attempt: on an approved one it is not spent.
    @Test
    void anApprovedAttemptWithShieldDoesNotSpendItAndStillCreditsTheCoins() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "APPROVED", "50.00", shield));

            assertEquals(1, audit.lines("SHIELD_KEPT_ATTEMPT_APPROVED").size());
        }

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CHALLENGE_APPROVED", holdReleaseReason(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertBalance(account, "50.00");
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("EQUIPPED", itemStatus(shield));
        assertEquals(1, remainingUses(shield));
        assertNull(reservedChallengeId(shield));
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "LIQUIDATION_APPLIED", 1));
    }

    @Test
    void anApprovedAttemptReturnsTheReservedItemsMotorDidNotList() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID used = buyAndEquipItem(account);
        // Another effect: only one item per effect is reserved.
        UUID unlisted = buyAndEquipItem(account, "BOOST_XP", "BOOST_XP");
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(2));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", used));

        assertEquals("CONSUMED", itemStatus(used));
        assertEquals("EQUIPPED", itemStatus(unlisted));
        assertEquals(1, remainingUses(unlisted));
        assertNull(reservedChallengeId(unlisted));
    }

    @Test
    void aDisapprovedAttemptWithAShieldReservedButNotListedLosesTheLifeAndKeepsTheShield() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        UUID booster = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(2));
        Map<String, Integer> before = outboxEventTypes(account);

        // Motor lists only the booster: it did not report the shield, so it is not what saves the life.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", booster));

        assertEquals("COMMITTED", holdStatus(account, attempt));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("CONSUMED", itemStatus(booster));
        assertEquals("EQUIPPED", itemStatus(shield));
        assertEquals(1, remainingUses(shield));
        assertPublished(account, before, Map.of("LIFE_DEBITED", 1, "ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    @Test
    void aShieldIsDetectedByItsEffectNotByTheItemType() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, "PROTECTION", ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                disapprovedWithShield(account, attempt, shield, false));

        assertEquals("SHIELD_APPLIED", holdReleaseReason(account, attempt));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals("CONSUMED", itemStatus(shield));
    }

    // Motor never reserves a life for an LLM: if one arrives with a hold, the life is not taken.
    @Test
    void aDisapprovedLlmWithAHoldKeepsTheLifeAndDoesNotSpendTheShield() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "DISAPPROVE", "0", shield)
                            .replace("\"challenge_type\": \"NORMAL\"", "\"challenge_type\": \"LLM\""));

            assertEquals(1, audit.lines("CHALLENGE_FLAG_MISMATCH").size());
        }

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CHALLENGE_APPROVED", holdReleaseReason(account, attempt));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, intColumn(account, "total_lives_lost"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("EQUIPPED", itemStatus(shield));
        assertEquals(1, remainingUses(shield));
        assertPublished(account, before, Map.of("LIQUIDATION_APPLIED", 1));
    }

    // Scenario 36.
    @Test
    void aDisapprovedAttemptSpendsTheLifeAndReturnsTheUnusedItem() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));

        assertEquals("COMMITTED", holdStatus(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertEquals(1, intColumn(account, "total_lives_lost"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("EQUIPPED", itemStatus(item));
        assertNull(reservedChallengeId(item));
        // The lost life is the only thing published: no coins, and the unused item is not consumed.
        assertPublished(account, before, Map.of("LIFE_DEBITED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // Motor #134: with ABSORB_FAILURE it sends DISAPPROVE, subtractLive = false and the shield in activeItem.
    @Test
    void aDisapprovedAttemptWithShieldKeepsTheLifeAndSpendsOneChargeOfTheShield() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);
        int livesRows = ledgerRows("lives_ledgers", account);
        int coinsRows = ledgerRows("coins_ledgers", account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                disapprovedWithShield(account, attempt, shield, false));

        // The shield writes no entry at all, of any type, in either ledger.
        assertEquals(livesRows, ledgerRows("lives_ledgers", account));
        assertEquals(coinsRows, ledgerRows("coins_ledgers", account));
        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("SHIELD_APPLIED", holdReleaseReason(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, intColumn(account, "total_lives_lost"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("CONSUMED", itemStatus(shield));
        assertEquals(0, remainingUses(shield));
        // The shield never writes in the ledger: only the consumed item is published.
        assertPublished(account, before, Map.of("ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // The shield is detected by the item: the flag is only checked, so a wrong flag changes nothing.
    @Test
    void aDisapprovedAttemptWithShieldAndSubtractLiveTrueStillKeepsTheLife() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                disapprovedWithShield(account, attempt, shield, true));

        assertEquals("SHIELD_APPLIED", holdReleaseReason(account, attempt));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
    }

    @Test
    void aDisapprovedAttemptWithATwoChargeShieldReturnsItAvailableWithOneChargeLess() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, TWO_CHARGE_ITEM, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);
        int livesRows = ledgerRows("lives_ledgers", account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                disapprovedWithShield(account, attempt, shield, false));

        assertEquals(livesRows, ledgerRows("lives_ledgers", account));
        assertEquals("SHIELD_APPLIED", holdReleaseReason(account, attempt));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals("EQUIPPED", itemStatus(shield));
        assertEquals(1, remainingUses(shield));
        assertNull(reservedChallengeId(shield));
        // It only reaches CONSUMED (and publishes) when the last charge is spent.
        assertPublished(account, before, Map.of("LIQUIDATION_APPLIED", 1));
    }

    @Test
    void aDisapprovedAttemptWithoutShieldStillSpendsTheLife() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID booster = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", booster));

        assertEquals("COMMITTED", holdStatus(account, attempt));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertEquals(1, intColumn(account, "total_lives_lost"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("CONSUMED", itemStatus(booster));
        assertPublished(account, before, Map.of("LIFE_DEBITED", 1, "ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // ---- reprocessing a disapproved attempt (Motor #134) -------------------------------------

    @Test
    void theSameEventIdOfADisapprovedAttemptWithShieldIsDiscardedWithoutChanges() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, TWO_CHARGE_ITEM, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = UUID.randomUUID().toString();
        String payload = disapprovedWithShield(account, attempt, shield, false);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);
        Map<String, Integer> afterFirst = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);

        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(1, remainingUses(shield));
        assertEquals("SHIELD_APPLIED", holdReleaseReason(account, attempt));
        assertPublished(account, afterFirst, Map.of());
    }

    @Test
    void anotherEventIdOfADisapprovedAttemptWithShieldIsRejectedAsAlreadySettledAndChangesNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, TWO_CHARGE_ITEM, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                disapprovedWithShield(account, attempt, shield, false));
        Map<String, Integer> afterFirst = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                disapprovedWithShield(account, attempt, shield, false));

        // The hold was closed by a liquidation: the retry is rejected as a business error, nothing else moves.
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, intColumn(account, "total_lives_lost"));
        assertEquals(1, remainingUses(shield));
        assertPublished(account, afterFirst, Map.of("LIQUIDATION_REJECTED", 1));
    }

    private static String disapprovedWithShield(Fixture account, String attempt, UUID shield,
                                                boolean subtractLive) {
        return completed(account, attempt, "DISAPPROVE", "0", shield)
                .replace("\"subtract_live\": true", "\"subtract_live\": " + subtractLive)
                .replace("\"subtract_live\": false", "\"subtract_live\": " + subtractLive);
    }

    @Test
    void aStudentCanLoseAnAttemptAndThenPassTheNextOne() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String failed = UUID.randomUUID().toString();
        reserve(account, failed).andExpect(status().isCreated());
        Map<String, Integer> beforeFailure = outboxEventTypes(account);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, failed, "DISAPPROVE", "0", null));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertPublished(account, beforeFailure, Map.of("LIFE_DEBITED", 1, "LIQUIDATION_APPLIED", 1));

        // The failed attempt id is dead: the retry is a new attempt with its own id.
        String retry = UUID.randomUUID().toString();
        reserve(account, retry).andExpect(status().isCreated());
        assertEquals(1, intColumn(account, "reserved_lives"));
        Map<String, Integer> beforeRetry = outboxEventTypes(account);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, retry, "APPROVED", "50.00", null));

        assertEquals("COMMITTED", holdStatus(account, failed));
        assertEquals("RELEASED", holdStatus(account, retry));
        assertEquals("CHALLENGE_APPROVED", holdReleaseReason(account, retry));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertEquals(1, intColumn(account, "total_lives_lost"));
        assertBalance(account, "50.00");
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertPublished(account, beforeRetry, Map.of("BALANCE_CREDITED", 1, "LIQUIDATION_APPLIED", 1));
    }

    @Test
    void anAbortedAttemptReleasesTheLifeAndTheItemWithoutTouchingTheLedgers() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CHALLENGE_ABORTED", holdReleaseReason(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("EQUIPPED", itemStatus(item));
        // Aborting is the only path that announces the released hold, and it moves no money.
        assertPublished(account, before, Map.of("LIFE_HOLD_RELEASED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // ---- without a life at stake -------------------------------------------------------------

    // The attempt started with lifeAtStake = false: there is no hold, so the life is never touched. The items are.
    @Test
    void anApprovedAttemptWithoutALifeAtStakeCreditsTheCoinsAndConsumesTheItemWithoutTouchingTheLife()
            throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", item));

        assertEquals(0, holdCount(account));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertBalance(account, "50.00");
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("CONSUMED", itemStatus(item));
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // Motor pays an approved LLM with XP only (coins = 0): it settles with no credit, but the item is consumed.
    @Test
    void anApprovedLlmWithZeroCoinsSettlesWithoutCreditingAndConsumesTheItem() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedLlm(account, attempt, "APPROVED", "0", item));

        assertBalance(account, "0.00");
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals("CONSUMED", itemStatus(item));
        assertPublished(account, before, Map.of("ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // The same when resources carries no coins at all: the reader takes it as 0 in an approved attempt.
    @Test
    void anApprovedLlmWithoutCoinsInResourcesSettlesWithoutCreditingAndConsumesTheItem() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedLlm(account, attempt, "APPROVED", null, item));

        assertBalance(account, "0.00");
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("CONSUMED", itemStatus(item));
        assertPublished(account, before, Map.of("ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // An LLM never starts with a life at stake, so a hold is an error of Motor: it is audited and released as
    // approved, the life is untouched, and there is still no credit.
    @Test
    void anApprovedLlmWithZeroCoinsAndAHoldReleasesItWithoutCreditingAndConsumesTheItem() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completedLlm(account, attempt, "APPROVED", "0", item));

            assertEquals(1, audit.lines("CHALLENGE_FLAG_MISMATCH").size());
        }

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CHALLENGE_APPROVED", holdReleaseReason(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertBalance(account, "0.00");
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("CONSUMED", itemStatus(item));
        assertPublished(account, before, Map.of("ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // Motor sends substract_live = true on every disapproved attempt: without a hold it is discarded.
    @Test
    void aDisapprovedAttemptWithoutALifeAtStakeCostsNoLifeAndReturnsTheUnusedItem() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));

        assertEquals(0, holdCount(account));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, intColumn(account, "total_lives_lost"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("EQUIPPED", itemStatus(item));
        assertNull(reservedChallengeId(item));
        assertPublished(account, before, Map.of("LIQUIDATION_APPLIED", 1));
    }

    // Without a life at stake a shield has nothing to absorb: it goes back to AVAILABLE with its charges intact.
    @Test
    void aDisapprovedAttemptWithoutALifeAtStakeDoesNotSpendTheShieldMotorListed() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);
        int livesRows = ledgerRows("lives_ledgers", account);
        int coinsRows = ledgerRows("coins_ledgers", account);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "DISAPPROVE", "0", shield));

            assertEquals(1, audit.lines("SHIELD_KEPT_NO_LIFE_AT_STAKE").size());
        }

        assertEquals(livesRows, ledgerRows("lives_ledgers", account));
        assertEquals(coinsRows, ledgerRows("coins_ledgers", account));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("EQUIPPED", itemStatus(shield));
        assertEquals(1, remainingUses(shield));
        assertNull(reservedChallengeId(shield));
        assertPublished(account, before, Map.of("LIQUIDATION_APPLIED", 1));
    }

    @Test
    void anApprovedAttemptWithoutALifeAtStakeDoesNotSpendTheShieldButCreditsTheCoins() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);
        int livesRows = ledgerRows("lives_ledgers", account);
        int coinsRows = ledgerRows("coins_ledgers", account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", shield));

        // Only the coins credit is written; the shield and the missing life add nothing.
        assertEquals(livesRows, ledgerRows("lives_ledgers", account));
        assertEquals(coinsRows + 1, ledgerRows("coins_ledgers", account));
        assertBalance(account, "50.00");
        assertEquals("EQUIPPED", itemStatus(shield));
        assertEquals(1, remainingUses(shield));
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "LIQUIDATION_APPLIED", 1));
    }

    @Test
    void withoutALifeAtStakeTheOtherListedItemsAreStillConsumed() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        UUID booster = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", shield).replace("[\"" + shield + "\"]",
                        "[\"" + shield + "\", \"" + booster + "\"]"));

        assertEquals("EQUIPPED", itemStatus(shield));
        assertEquals("CONSUMED", itemStatus(booster));
        assertPublished(account, before, Map.of("ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    @Test
    void anApprovedAttemptWithoutALifeAtStakeIsSettledEvenForAnAccountWithoutLives() throws Exception {
        Fixture account = account(0);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        assertBalance(account, "50.00");
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals(0, intColumn(account, "current_lives"));
    }

    // ---- idempotency -----------------------------------------------------------------------

    @Test
    void eachFlowRegistersItsEventOnceAndNoCollaboratorRegistersAnotherOne() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String approved = UUID.randomUUID().toString();
        String disapproved = UUID.randomUUID().toString();
        String abortedAttempt = UUID.randomUUID().toString();
        reserve(account, approved).andExpect(status().isCreated());
        reserve(account, disapproved).andExpect(status().isCreated());
        reserve(account, abortedAttempt).andExpect(status().isCreated());
        Fixture withoutLives = account(0);

        // The eventId is the primary key, so the only way to see a second registration by a collaborator is to
        // count the rows of the table before and after: each flow must add exactly one, the orchestrator's.
        assertAddsOneRow("CHALLENGE_COMPLETED", eventId -> dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR,
                account, completed(account, approved, "APPROVED", "50.00", item), eventId));
        assertAddsOneRow("CHALLENGE_COMPLETED", eventId -> dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR,
                account, completed(account, disapproved, "DISAPPROVE", "0", null), eventId));
        assertAddsOneRow("CHALLENGE_ABORTED", eventId -> dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR,
                account, aborted(account, abortedAttempt), eventId));
        assertAddsOneRow("CHALLENGE_COMPLETED", eventId -> dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR,
                withoutLives, completedRecovery(withoutLives, UUID.randomUUID().toString(), "APPROVED"), eventId));
    }

    /** Runs a flow with a fresh eventId and checks it registered one idempotency row, the one of that event. */
    private void assertAddsOneRow(String eventType, Consumer<String> flow) {
        String eventId = UUID.randomUUID().toString();
        long before = processedEventsCount();
        flow.accept(eventId);
        assertEquals(before + 1, processedEventsCount(), "idempotency rows added by the flow");
        assertRegistered(eventId, eventType);
    }

    // ---- recovery challenge (challengeType LIVES) -----------------------------------------

    @Test
    void anApprovedRecoveryChallengeGivesBackOneLifeWithoutAReservation() throws Exception {
        Fixture account = account(0);
        String attempt = UUID.randomUUID().toString();
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, attempt, "APPROVED"));

        assertEquals(1, intColumn(account, "current_lives"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals(0, holdCount(account));
        assertPublished(account, before, Map.of("LIFE_CREDITED", 1, "LIQUIDATION_APPLIED", 1));
    }

    @Test
    void aDisapprovedRecoveryChallengeChangesNothing() throws Exception {
        Fixture account = account(0);
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, UUID.randomUUID().toString(), "DISAPPROVE"));

        assertEquals(0, intColumn(account, "current_lives"));
        assertEquals(0, intColumn(account, "total_lives_lost"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertPublished(account, before, Map.of("LIQUIDATION_APPLIED", 1));
    }

    // #585: the bonuses are a part of resources.coins, so the attempt is credited in two entries.
    @Test
    void anApprovedAttemptWithBonusesWritesTheCreditAndTheBonusAsTwoEntriesOfTheAttempt() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                withBonuses(completed(account, attempt, "APPROVED", "214.00", null), "114.00"));

        Map<String, Object> credit = jdbcTemplate.queryForMap("SELECT amount, balance_after, source_reference_id "
                + "FROM coins_ledgers WHERE account_id = ? AND movement_type = 'CHALLENGE_CREDIT'",
                account.id().toString());
        Map<String, Object> bonus = jdbcTemplate.queryForMap("SELECT amount, balance_after, source_reference_id "
                + "FROM coins_ledgers WHERE account_id = ? AND movement_type = 'CHALLENGE_BONUS_CREDIT'",
                account.id().toString());
        assertAll(
                () -> assertEquals(2, ledgerRows("coins_ledgers", account), "the credit and the bonus"),
                () -> assertEquals(0, new BigDecimal("100.00").compareTo((BigDecimal) credit.get("amount"))),
                () -> assertEquals(0, new BigDecimal("100.00").compareTo((BigDecimal) credit.get("balance_after"))),
                () -> assertEquals(attempt, credit.get("source_reference_id")),
                () -> assertEquals(0, new BigDecimal("114.00").compareTo((BigDecimal) bonus.get("amount"))),
                () -> assertEquals(0, new BigDecimal("214.00").compareTo((BigDecimal) bonus.get("balance_after"))),
                () -> assertEquals(attempt, bonus.get("source_reference_id")),
                () -> assertBalance(account, "214.00"),
                () -> assertPublished(account, before, Map.of("BALANCE_CREDITED", 2, "LIQUIDATION_APPLIED", 1)));
    }

    @Test
    void bonusesThatAreTheWholeAmountLeaveOnlyTheBonusEntry() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                withBonuses(completed(account, attempt, "APPROVED", "50.00", null), "50.00"));

        assertAll(
                () -> assertEquals(1, ledgerRows("coins_ledgers", account)),
                () -> assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT")),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_BONUS_CREDIT")),
                () -> assertBalance(account, "50.00"));
    }

    @Test
    void bonusesAboveTheCoinsAreIgnoredAndTheAttemptIsCreditedAsOneEntry() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    withBonuses(completed(account, attempt, "APPROVED", "100.00", null), "100.01"));

            assertEquals(1, audit.lines("CHALLENGE_FLAG_MISMATCH").size());
        }

        assertAll(
                () -> assertEquals(1, ledgerRows("coins_ledgers", account)),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT")),
                () -> assertBalance(account, "100.00"));
    }

    @Test
    void anUnreadableBonusesFieldIsAuditedAndTheAttemptIsCreditedAsBefore() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String closure = completed(account, attempt, "APPROVED", "80.00", null)
                .replace("\"resources\": {", "\"resources\": {\"bonuses\": \"broken\", ");

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);

            assertEquals(1, audit.lines("CHALLENGE_FLAG_MISMATCH").size());
        }

        assertAll(
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT")),
                () -> assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_BONUS_CREDIT")),
                () -> assertBalance(account, "80.00"));
    }
}
