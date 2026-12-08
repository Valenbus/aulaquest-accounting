package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The row of a transition: what it copies from the item, what it derives from the kind of
 * transition, and what it refuses to build.
 */
class InventoryItemTransitionEntityTest {

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final String CHALLENGE = "chl-1";

    @Test
    void aReservationRowComesFromEquippedAndLeavesTheItemReserved() {
        InventoryItemEntity item = equipped(3);
        item.reserve(CHALLENGE);

        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.of(UUID.randomUUID(), item, CHALLENGE,
                ItemTransitionType.RESERVED, false);

        assertEquals(ItemTransitionType.RESERVED, row.getTransitionType());
        assertEquals(ItemStatus.EQUIPPED, row.getFromStatus());
        assertEquals(ItemStatus.RESERVED, row.getToStatus());
        assertFalse(row.isChargeSpent());
        assertEquals(3, row.getRemainingUsesAfter());
    }

    @Test
    void aReleaseRowComesFromReservedAndLeavesTheItemAvailable() {
        InventoryItemEntity item = reserved(3);
        item.release();

        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.of(UUID.randomUUID(), item, CHALLENGE,
                ItemTransitionType.RELEASED, false);

        assertEquals(ItemStatus.RESERVED, row.getFromStatus());
        assertEquals(ItemStatus.AVAILABLE, row.getToStatus());
        assertFalse(row.isChargeSpent());
        assertEquals(3, row.getRemainingUsesAfter());
    }

    @Test
    void aResolutionThatSpendsAChargeKeepsTheItemEquippedWhileItHasChargesLeft() {
        InventoryItemEntity item = reserved(3);
        item.resolve(CHALLENGE, true, Instant.now());

        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.of(UUID.randomUUID(), item, CHALLENGE,
                ItemTransitionType.RESOLVED, true);

        assertEquals(ItemStatus.RESERVED, row.getFromStatus());
        assertEquals(ItemStatus.EQUIPPED, row.getToStatus());
        assertTrue(row.isChargeSpent());
        assertEquals(2, row.getRemainingUsesAfter());
    }

    @Test
    void aResolutionThatSpendsTheLastChargeLeavesTheItemConsumedWithNoChargesLeft() {
        InventoryItemEntity item = reserved(1);
        item.resolve(CHALLENGE, true, Instant.now());

        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.of(UUID.randomUUID(), item, CHALLENGE,
                ItemTransitionType.RESOLVED, true);

        assertEquals(ItemStatus.CONSUMED, row.getToStatus());
        assertTrue(row.isChargeSpent());
        assertEquals(0, row.getRemainingUsesAfter());
    }

    @Test
    void aResolutionWithoutSpendingKeepsTheCharges() {
        InventoryItemEntity item = reserved(2);
        item.resolve(CHALLENGE, false, Instant.now());

        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.of(UUID.randomUUID(), item, CHALLENGE,
                ItemTransitionType.RESOLVED, false);

        assertEquals(ItemStatus.EQUIPPED, row.getToStatus());
        assertFalse(row.isChargeSpent());
        assertEquals(2, row.getRemainingUsesAfter());
    }

    @Test
    void theRowCopiesTheAccountTheItemAndTheAttemptAndStartsActive() {
        InventoryItemEntity item = reserved(1);
        UUID rowId = UUID.randomUUID();

        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.of(rowId, item, CHALLENGE,
                ItemTransitionType.RESERVED, false);

        assertEquals(rowId, row.getId());
        assertEquals(ACCOUNT, row.getAccountId());
        assertEquals(item.getId(), row.getItemId());
        assertEquals(CHALLENGE, row.getChallengeId());
        assertTrue(row.isActive());
    }

    @ParameterizedTest
    @EnumSource(value = ItemTransitionType.class, names = {"RESERVED", "RELEASED"})
    void onlyAResolutionCanSpendACharge(ItemTransitionType type) {
        InventoryItemEntity item = reserved(2);

        assertThrows(IllegalArgumentException.class,
                () -> InventoryItemTransitionEntity.of(UUID.randomUUID(), item, CHALLENGE, type, true));
    }

    @Test
    void theRowNeedsItsIdTheItemAndTheKindOfTransition() {
        InventoryItemEntity item = reserved(1);

        assertThrows(IllegalArgumentException.class, () -> InventoryItemTransitionEntity.of(null, item, CHALLENGE,
                ItemTransitionType.RESERVED, false));
        assertThrows(IllegalArgumentException.class, () -> InventoryItemTransitionEntity.of(UUID.randomUUID(),
                null, CHALLENGE, ItemTransitionType.RESERVED, false));
        assertThrows(IllegalArgumentException.class, () -> InventoryItemTransitionEntity.of(UUID.randomUUID(),
                item, CHALLENGE, null, false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "123456789012345678901234567890123456x"})
    void anAttemptThatIsBlankOrLongerThanTheColumnIsRefused(String attempt) {
        InventoryItemEntity item = reserved(1);

        assertThrows(IllegalArgumentException.class, () -> InventoryItemTransitionEntity.of(UUID.randomUUID(),
                item, attempt, ItemTransitionType.RESERVED, false));
    }

    @Test
    void aMissingAttemptIsRefused() {
        InventoryItemEntity item = reserved(1);

        assertThrows(IllegalArgumentException.class, () -> InventoryItemTransitionEntity.of(UUID.randomUUID(),
                item, null, ItemTransitionType.RESERVED, false));
    }

    @Test
    void anAttemptOfExactlyTheColumnLengthIsAccepted() {
        InventoryItemEntity item = reserved(1);
        String attempt = UUID.randomUUID().toString();
        assertEquals(36, attempt.length());

        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.of(UUID.randomUUID(), item, attempt,
                ItemTransitionType.RESERVED, false);

        assertEquals(attempt, row.getChallengeId());
    }

    private static InventoryItemEntity equipped(int maxCharges) {
        InventoryItemEntity item = InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-1", maxCharges, null, null, null, null, true));
        item.equip(EquipmentRow.PRACTICAL);
        return item;
    }

    private static InventoryItemEntity reserved(int maxCharges) {
        InventoryItemEntity item = equipped(maxCharges);
        item.reserve(CHALLENGE);
        return item;
    }

    @Test
    void aRestoredRowOfAConsumedItemGoesFromConsumedToAvailableAndSpendsNoCharge() {
        InventoryItemEntity item = reserved(1);
        item.resolve(CHALLENGE, true, Instant.now());
        item.restoreCharge();

        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.restored(UUID.randomUUID(), item,
                CHALLENGE, ItemStatus.CONSUMED);

        assertEquals(ItemTransitionType.CHARGE_RESTORED, row.getTransitionType());
        assertEquals(ItemStatus.CONSUMED, row.getFromStatus());
        assertEquals(ItemStatus.AVAILABLE, row.getToStatus());
        assertFalse(row.isChargeSpent());
        assertEquals(1, row.getRemainingUsesAfter());
        assertEquals(item.getId(), row.getItemId());
    }

    @Test
    void aRestoredRowOfAnItemThatKeptItsStatusHasTheSameStatusBeforeAndAfter() {
        InventoryItemEntity item = reserved(3);
        item.resolve(CHALLENGE, true, Instant.now());
        item.restoreCharge();

        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.restored(UUID.randomUUID(), item,
                CHALLENGE, ItemStatus.EQUIPPED);

        assertEquals(ItemStatus.EQUIPPED, row.getFromStatus());
        assertEquals(ItemStatus.EQUIPPED, row.getToStatus());
        assertEquals(3, row.getRemainingUsesAfter());
    }

    @Test
    void aRestoredRowNeedsItsData() {
        InventoryItemEntity item = reserved(1);
        assertThrows(IllegalArgumentException.class, () -> InventoryItemTransitionEntity.restored(null, item,
                CHALLENGE, ItemStatus.CONSUMED));
        assertThrows(IllegalArgumentException.class, () -> InventoryItemTransitionEntity.restored(UUID.randomUUID(),
                null, CHALLENGE, ItemStatus.CONSUMED));
        assertThrows(IllegalArgumentException.class, () -> InventoryItemTransitionEntity.restored(UUID.randomUUID(),
                item, CHALLENGE, null));
        assertThrows(IllegalArgumentException.class, () -> InventoryItemTransitionEntity.restored(UUID.randomUUID(),
                item, " ", ItemStatus.CONSUMED));
    }

    @Test
    void aRectificationSpentRowCarriesItsRevisionAndTheSpentCharge() {
        InventoryItemEntity item = equipped(1);
        ItemStatus before = item.getStatus();
        item.spendChargeForRectification(CHALLENGE);

        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.rectificationSpent(UUID.randomUUID(), item,
                CHALLENGE, before, 3);

        assertEquals(ItemTransitionType.RECTIFICATION_SPENT, row.getTransitionType());
        assertEquals(ItemStatus.EQUIPPED, row.getFromStatus());
        assertEquals(ItemStatus.CONSUMED, row.getToStatus());
        assertTrue(row.isChargeSpent());
        assertEquals(0, row.getRemainingUsesAfter());
        assertEquals(3, row.getResultRevision());
    }

    @Test
    void aRectificationRestoredRowSpendsNothingAndCarriesItsRevision() {
        InventoryItemEntity item = reserved(2);
        item.resolve(CHALLENGE, true, Instant.now());
        item.restoreCharge();

        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.rectificationRestored(UUID.randomUUID(),
                item, CHALLENGE, ItemStatus.AVAILABLE, 4);

        assertEquals(ItemTransitionType.RECTIFICATION_RESTORED, row.getTransitionType());
        assertFalse(row.isChargeSpent());
        assertEquals(2, row.getRemainingUsesAfter());
        assertEquals(4, row.getResultRevision());
    }

    @Test
    void theRowsOfAClosureAndOfAReversalHaveNoRevision() {
        InventoryItemEntity item = reserved(2);
        item.resolve(CHALLENGE, true, Instant.now());

        assertEquals(null, InventoryItemTransitionEntity.of(UUID.randomUUID(), item, CHALLENGE,
                ItemTransitionType.RESOLVED, true).getResultRevision());
        item.restoreCharge();
        assertEquals(null, InventoryItemTransitionEntity.restored(UUID.randomUUID(), item, CHALLENGE,
                ItemStatus.AVAILABLE).getResultRevision());
    }

    @Test
    void aRectificationRowRefusesARevisionBelowOneOrAMissingStatus() {
        InventoryItemEntity item = reserved(2);
        item.resolve(CHALLENGE, true, Instant.now());

        assertThrows(IllegalArgumentException.class, () -> InventoryItemTransitionEntity.rectificationRestored(
                UUID.randomUUID(), item, CHALLENGE, ItemStatus.AVAILABLE, 0));
        assertThrows(IllegalArgumentException.class, () -> InventoryItemTransitionEntity.rectificationSpent(
                UUID.randomUUID(), item, CHALLENGE, null, 2));
    }
}
