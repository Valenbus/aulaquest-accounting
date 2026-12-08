package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResult;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What a CHALLENGE_ABORTED releases, against the real database: only the
 * items and the hold of that attempt in that account, never the ledgers.
 * The cases that depend on challenge_settlements are out of this class.
 */
class ChallengeAbortMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String ABORTED = "CHALLENGE_ABORTED";

    @Autowired
    private InventoryItemTransactionService equipmentTransactions;

    @ParameterizedTest
    @ValueSource(strings = {"CANCELLED_BY_PROFESSOR", "TIMEOUT", "SYSTEM_ERROR"})
    void anAbortDoesNotReleaseTheItemsOfAnotherAttemptOfTheSameAccount(String closureReason) throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID itemOfA = buyAndEquipItem(account);
        String attemptA = UUID.randomUUID().toString();
        reserve(account, attemptA).andExpect(status().isCreated());
        // The reservation takes every EQUIPPED item, so the second one is equipped only
        // after A reserved the first, with another effect: A holds its effect in the row.
        UUID itemOfB = buyAndEquipItem(account, InventoryItemFixtures.SHIELD,
                InventoryItemFixtures.ABSORB_FAILURE);
        String attemptB = UUID.randomUUID().toString();
        reserve(account, attemptB).andExpect(status().isCreated());
        int coinRows = ledgerRows("coins_ledgers", account);
        int lifeRows = ledgerRows("lives_ledgers", account);

        String payload = aborted(account, attemptA)
                .replace("\"closure_reason\": \"CANCELLED_BY_PROFESSOR\"",
                        "\"closure_reason\": \"" + closureReason + "\"");
        assertTrue(payload.contains("\"closure_reason\": \"" + closureReason + "\""));
        dispatch(CHALLENGES_EVENTS, ABORTED, MOTOR, account, payload);

        assertEquals("EQUIPPED", itemStatus(itemOfA));
        assertEquals("RESERVED", itemStatus(itemOfB));
        assertEquals(attemptB, reservedChallengeId(itemOfB));
        assertEquals("PENDING", holdStatus(account, attemptB));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals(coinRows, ledgerRows("coins_ledgers", account));
        assertEquals(lifeRows, ledgerRows("lives_ledgers", account));
    }

    @Test
    void anAbortDoesNotReleaseTheItemsOfAnotherAccountWithTheSameAttemptId() throws Exception {
        String attempt = UUID.randomUUID().toString();
        Fixture aborted = account(INITIAL_LIVES);
        buyAndEquipItem(aborted);
        reserve(aborted, attempt).andExpect(status().isCreated());
        Fixture other = account(INITIAL_LIVES);
        UUID itemOfOther = buyAndEquipItem(other);
        reserve(other, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(other);

        dispatch(CHALLENGES_EVENTS, ABORTED, MOTOR, aborted, aborted(aborted, attempt));

        assertEquals("RELEASED", holdStatus(aborted, attempt));
        assertEquals("RESERVED", itemStatus(itemOfOther));
        assertEquals(attempt, reservedChallengeId(itemOfOther));
        assertEquals("PENDING", holdStatus(other, attempt));
        assertEquals(1, intColumn(other, "reserved_lives"));
        assertPublished(other, before, Map.of());
    }

    /**
     * Without a PENDING hold the abort only releases the items: NORMAL started
     * with life_at_stake = false, and LIVES, which Motor never reserves.
     * Accounting does not read challenge_type in an abort.
     */
    @ParameterizedTest
    @ValueSource(strings = {"NORMAL", "LIVES"})
    void anAbortWithoutAPendingHoldReleasesOnlyTheItemsAndAnnouncesNoHold(String challengeType)
            throws Exception {
        Fixture account = account(INITIAL_LIVES, "100.00");
        String attempt = UUID.randomUUID().toString();
        UUID item = null;
        if ("NORMAL".equals(challengeType)) {
            item = buyAndEquipItem(account);
            reserve(account, attempt, false).andExpect(status().isCreated());
        }
        String payload = aborted(account, attempt)
                .replace("\"challenge_type\": \"NORMAL\"", "\"challenge_type\": \"" + challengeType + "\"");
        assertTrue(payload.contains("\"challenge_type\": \"" + challengeType + "\""), "challenge_type of the payload");
        int coinRows = ledgerRows("coins_ledgers", account);
        int lifeRows = ledgerRows("lives_ledgers", account);
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, ABORTED, MOTOR, account, payload);

        assertEquals(0, holdCount(account));
        if (item != null) {
            assertEquals("EQUIPPED", itemStatus(item));
            assertNull(reservedChallengeId(item));
        }
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertBalance(account, "100.00");
        assertEquals(coinRows, ledgerRows("coins_ledgers", account));
        assertEquals(lifeRows, ledgerRows("lives_ledgers", account));
        assertPublished(account, before, Map.of("LIQUIDATION_APPLIED", 1));
    }
    @Test
    void anAbortReleasesEquipmentAndWritesNoLifeLedger() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = equippedItemInRow(account, "THEORETICAL");
        String attempt = UUID.randomUUID().toString();
        reserveRaw(account.course(), reserveBody(account, attempt, false)
                .replace("\"content_type\": \"PRACTICAL\"", "\"content_type\": \"THEORETICAL\""))
                .andExpect(status().isCreated());
        int lifeRows = ledgerRows("lives_ledgers", account);
        int coinRows = ledgerRows("coins_ledgers", account);

        dispatch(CHALLENGES_EVENTS, ABORTED, MOTOR, account, aborted(account, attempt));

        assertEquals("EQUIPPED", itemStatus(item));
        assertEquals("THEORETICAL", equippedRow(item));
        assertNull(reservedChallengeId(item));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(lifeRows, ledgerRows("lives_ledgers", account));
        assertEquals(coinRows, ledgerRows("coins_ledgers", account));
    }

    @Test
    void aLateAbortOfAAfterBAgainCannotReleaseB() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attemptA = UUID.randomUUID().toString();
        reserve(account, attemptA).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, ABORTED, MOTOR, account, aborted(account, attemptA));
        assertEquals("EQUIPPED", itemStatus(item));
        equipmentTransactions.replaceEquippedSelection(account.student(), account.course(),
                List.of(new EquipSelectionItem(item, EquipmentRow.PRACTICAL)));
        String attemptB = UUID.randomUUID().toString();
        reserve(account, attemptB).andExpect(status().isCreated());
        assertEquals("RESERVED", itemStatus(item));
        assertEquals(attemptB, reservedChallengeId(item));

        dispatch(CHALLENGES_EVENTS, ABORTED, MOTOR, account, aborted(account, attemptA));

        assertEquals("RESERVED", itemStatus(item));
        assertEquals(attemptB, reservedChallengeId(item));
        assertEquals("PENDING", holdStatus(account, attemptB));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals("ATTEMPT_ALREADY_ABORTED", rejectionReason(account, attemptA));
    }

    @Test
    void aFullSelectionCannotMoveAReservedItemAndTheAbortReturnsItToItsRow() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());

        EquipSelectionResult selection = equipmentTransactions.replaceEquippedSelection(account.student(),
                account.course(), List.of());

        assertTrue(selection.rejected().isEmpty());
        assertEquals("RESERVED", itemStatus(item));
        assertEquals("PRACTICAL", equippedRow(item));

        dispatch(CHALLENGES_EVENTS, ABORTED, MOTOR, account, aborted(account, attempt));

        assertEquals("EQUIPPED", itemStatus(item));
        assertEquals("PRACTICAL", equippedRow(item));
    }

    @Test
    void anUnusedItemStaysInItsRowAndEntersTheNextAttemptWithoutBeingEquippedAgain() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String closed = UUID.randomUUID().toString();
        reserve(account, closed, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, closed, "APPROVED", "10.00", null));
        assertEquals("EQUIPPED", itemStatus(item));
        assertEquals("PRACTICAL", equippedRow(item));

        String next = UUID.randomUUID().toString();
        reserve(account, next, false).andExpect(status().isCreated());

        assertEquals("RESERVED", itemStatus(item));
        assertEquals(next, reservedChallengeId(item));
        assertEquals("PRACTICAL", equippedRow(item));
    }

    @Test
    void twoAttemptsAtOnceTakeOneUnitEachAndBothGoBackToTheirRow() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID practical = equippedItemInRow(account, "PRACTICAL");
        UUID theoretical = equippedItemInRow(account, "THEORETICAL");
        String first = UUID.randomUUID().toString();
        String second = UUID.randomUUID().toString();
        reserve(account, first, false).andExpect(status().isCreated());
        reserveRaw(account.course(), reserveBody(account, second, false)
                .replace("\"content_type\": \"PRACTICAL\"", "\"content_type\": \"THEORETICAL\""))
                .andExpect(status().isCreated());
        assertEquals(first, reservedChallengeId(practical));
        assertEquals(second, reservedChallengeId(theoretical));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, first, "APPROVED", "10.00", null));
        dispatch(CHALLENGES_EVENTS, ABORTED, MOTOR, account, aborted(account, second));

        assertEquals("EQUIPPED", itemStatus(practical));
        assertEquals("PRACTICAL", equippedRow(practical));
        assertEquals("EQUIPPED", itemStatus(theoretical));
        assertEquals("THEORETICAL", equippedRow(theoretical));
    }

    @Test
    void anAbortOfALegacyRowlessReservationFallsBackToAvailable() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        UUID item = reservedRowlessItem(account, attempt);

        dispatch(CHALLENGES_EVENTS, ABORTED, MOTOR, account, aborted(account, attempt));

        assertEquals("AVAILABLE", itemStatus(item));
        assertNull(reservedChallengeId(item));
    }

    @Test
    void anAbortedSettledAttemptCannotBeReservedAgain() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, ABORTED, MOTOR, account, aborted(account, attempt));

        reserve(account, attempt, false)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("CHALLENGE_ALREADY_RESOLVED"));

        assertEquals("EQUIPPED", itemStatus(item));
        assertEquals(0, holdCount(account));
    }


    private UUID equippedItemInRow(Fixture account, String row) {
        UUID item = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type,"
                        + " item_effect, applicable_challenge_scope, multiplier, order_id, status, equipped_row,"
                        + " max_charges, remaining_uses, created_user, last_updated_user)"
                        + " VALUES (?, ?, ?, 'Item', 'BOOST_COINS', 'BOOST_COINS', 'ALL', ?, ?, 'EQUIPPED', ?, 1, 1,"
                        + " ?, ?)",
                item.toString(), account.id().toString(), UUID.randomUUID().toString(),
                InventoryItemFixtures.factorFor(InventoryItemFixtures.BOOST_COINS_EFFECT),
                UUID.randomUUID().toString(), row, "00000000-0000-0000-0000-000000000000",
                "00000000-0000-0000-0000-000000000000");
        return item;
    }

    private UUID reservedRowlessItem(Fixture account, String attempt) {
        UUID item = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type,"
                        + " item_effect, applicable_challenge_scope, order_id, status, equipped_row,"
                        + " reserved_challenge_id, max_charges, remaining_uses, created_user, last_updated_user)"
                        + " VALUES (?, ?, ?, 'Item', 'BOOST_COINS', 'BOOST_COINS', 'ALL', ?, 'RESERVED', NULL, ?,"
                        + " 1, 1, ?, ?)",
                item.toString(), account.id().toString(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), attempt, "00000000-0000-0000-0000-000000000000",
                "00000000-0000-0000-0000-000000000000");
        return item;
    }

    private String equippedRow(UUID item) {
        return jdbcTemplate.queryForObject("SELECT equipped_row FROM inventory_items WHERE id = ?", String.class,
                item.toString());
    }

}
