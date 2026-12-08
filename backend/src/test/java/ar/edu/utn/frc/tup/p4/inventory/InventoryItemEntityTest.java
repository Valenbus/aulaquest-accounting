package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for the inventory item state machine and its invariants. */
class InventoryItemEntityTest {

    private static final UUID ACCOUNT = UUID.randomUUID();

    @Test
    void createStartsAvailableWithFullCharges() {
        InventoryItemEntity item = available(3);
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertEquals(3, item.getMaxCharges());
        assertEquals(3, item.getRemainingUses());
        assertTrue(item.isActive());
        assertNotNull(item.getId());
        assertNull(item.getReservedChallengeId());
        assertNull(item.getConsumedChallengeId());
        assertNull(item.getConsumedDatetime());
    }

    /**
     * The UUID columns are CHAR(36) in MySQL, but Hibernate maps a UUID to
     * binary(16) unless told otherwise, and the app then fails at startup with
     * ddl-auto=validate. CI has no MySQL, so this test pins the mapping.
     * Checked by hand on 2026-09-24 against MySQL 8.0 from .compose: the app
     * starts without a validation error and UUID, ENUM and Instant values are
     * written and read back correctly.
     */
    @Test
    void everyUuidFieldIsMappedAsCharBecauseTheColumnsAreChar36() {
        List<Field> uuidFields = Arrays.stream(InventoryItemEntity.class.getDeclaredFields())
                .filter(field -> field.getType() == UUID.class).toList();

        assertEquals(Set.of("id", "accountId"), uuidFields.stream().map(Field::getName).collect(Collectors.toSet()));
        for (Field field : uuidFields) {
            JdbcTypeCode mapping = field.getAnnotation(JdbcTypeCode.class);
            assertNotNull(mapping, field.getName() + " needs @JdbcTypeCode(SqlTypes.CHAR)");
            assertEquals(SqlTypes.CHAR, mapping.value(), field.getName() + " must be mapped as CHAR");
        }
    }

    @Test
    void createRejectsNonPositiveMaxCharges() {
        assertThrows(IllegalArgumentException.class, () -> available(0));
    }

    @Test
    void createRejectsBlankIdentifiers() {
        assertThrows(IllegalArgumentException.class,
                () -> InventoryItemEntity.create(ACCOUNT, "system",
                        new ItemSnapshot("", "name", "type", "effect", ApplicableChallengeScope.ALL, "order", 2, null, null, null, null, true)));
        assertThrows(IllegalArgumentException.class,
                () -> InventoryItemEntity.create(ACCOUNT, "system",
                        new ItemSnapshot("cat", "name", "type", "effect", ApplicableChallengeScope.ALL, "", 2, null, null, null, null, true)));
    }

    @Test
    void equipMovesAvailableToEquipped() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.PRACTICAL);
        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
    }

    @Test
    void equipKeepsTheRowAndUnequipForgetsIt() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.THEORETICAL);
        assertEquals(EquipmentRow.THEORETICAL, item.getEquippedRow());

        item.unequip();

        assertNull(item.getEquippedRow());
    }

    @Test
    void equipRejectsARowThatDoesNotAdmitTheScope() {
        InventoryItemEntity practicalOnly = withScope(ApplicableChallengeScope.PRACTICAL_ONLY);

        assertThrows(IllegalArgumentException.class, () -> practicalOnly.equip(EquipmentRow.THEORETICAL));
        assertThrows(IllegalArgumentException.class, () -> practicalOnly.equip(null));
        assertEquals(ItemStatus.AVAILABLE, practicalOnly.getStatus());
        assertNull(practicalOnly.getEquippedRow());
    }

    @Test
    void moveToChangesTheRowOfAnEquippedItemOnly() {
        InventoryItemEntity item = available(2);
        assertThrows(IllegalStateException.class, () -> item.moveTo(EquipmentRow.PRACTICAL));
        item.equip(EquipmentRow.PRACTICAL);

        item.moveTo(EquipmentRow.THEORETICAL);

        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(EquipmentRow.THEORETICAL, item.getEquippedRow());
        assertThrows(IllegalArgumentException.class, () -> item.moveTo(null));
    }

    @Test
    void theRowStaysWhileReservedAndAfterAnUnusedAttemptAndGoesWithTheItem() {
        InventoryItemEntity released = available(2);
        released.equip(EquipmentRow.PRACTICAL);
        released.reserve("chl-1");
        assertEquals(EquipmentRow.PRACTICAL, released.getEquippedRow());
        released.release();

        InventoryItemEntity resolved = available(2);
        resolved.equip(EquipmentRow.PRACTICAL);
        resolved.reserve("chl-1");
        resolved.resolve("chl-1", true, Instant.now());

        InventoryItemEntity consumed = available(1);
        consumed.equip(EquipmentRow.PRACTICAL);
        consumed.reserve("chl-1");
        consumed.resolve("chl-1", true, Instant.now());

        assertNull(released.getEquippedRow());
        assertEquals(EquipmentRow.PRACTICAL, resolved.getEquippedRow());
        assertNull(consumed.getEquippedRow());
    }

    @Test
    void revokingOrConsumingByRectificationForgetsTheRow() {
        InventoryItemEntity revoked = available(2);
        revoked.equip(EquipmentRow.PRACTICAL);
        revoked.revoke();
        InventoryItemEntity lastCharge = available(1);
        lastCharge.equip(EquipmentRow.PRACTICAL);
        lastCharge.spendChargeForRectification("chl-1");
        InventoryItemEntity chargesLeft = available(2);
        chargesLeft.equip(EquipmentRow.PRACTICAL);
        chargesLeft.spendChargeForRectification("chl-1");

        assertNull(revoked.getEquippedRow());
        assertNull(lastCharge.getEquippedRow());
        // Le quedan cargas: sigue equipado en su fila.
        assertEquals(EquipmentRow.PRACTICAL, chargesLeft.getEquippedRow());
    }

    @Test
    void allChallengesAdmitsOnlyScopeAllAndIsTheDefaultRowOfAll() {
        assertTrue(EquipmentRow.ALL_CHALLENGES.admits(ApplicableChallengeScope.ALL));
        assertFalse(EquipmentRow.ALL_CHALLENGES.admits(ApplicableChallengeScope.PRACTICAL_ONLY));
        assertFalse(EquipmentRow.ALL_CHALLENGES.admits(ApplicableChallengeScope.THEORETICAL_ONLY));
        assertEquals(EquipmentRow.ALL_CHALLENGES, EquipmentRow.defaultRowFor(ApplicableChallengeScope.ALL));
        assertEquals(EquipmentRow.PRACTICAL, EquipmentRow.defaultRowFor(ApplicableChallengeScope.PRACTICAL_ONLY));
        assertEquals(EquipmentRow.THEORETICAL,
                EquipmentRow.defaultRowFor(ApplicableChallengeScope.THEORETICAL_ONLY));
    }

    @Test
    void eachScopeAdmitsItsRows() {
        assertTrue(EquipmentRow.PRACTICAL.admits(ApplicableChallengeScope.ALL));
        assertTrue(EquipmentRow.THEORETICAL.admits(ApplicableChallengeScope.ALL));
        assertTrue(EquipmentRow.PRACTICAL.admits(ApplicableChallengeScope.PRACTICAL_ONLY));
        assertFalse(EquipmentRow.THEORETICAL.admits(ApplicableChallengeScope.PRACTICAL_ONLY));
        assertTrue(EquipmentRow.THEORETICAL.admits(ApplicableChallengeScope.THEORETICAL_ONLY));
        assertFalse(EquipmentRow.PRACTICAL.admits(ApplicableChallengeScope.THEORETICAL_ONLY));
    }

    private static InventoryItemEntity withScope(ApplicableChallengeScope scope) {
        return InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-1", "Boost", "BOOST", "BOOST_COINS", scope, "ord-1", 2, null, null, null, InventoryItemFixtures.BOOST_MULTIPLIER, true));
    }

    @Test
    void equipRejectsNonAvailable() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.PRACTICAL);
        assertThrows(IllegalStateException.class, () -> item.equip(EquipmentRow.PRACTICAL));
    }

    @Test
    void revokeMovesAvailableAndEquippedToRevoked() {
        InventoryItemEntity unused = available(2);
        InventoryItemEntity equipped = available(2);
        equipped.equip(EquipmentRow.PRACTICAL);

        unused.revoke();
        equipped.revoke();

        assertEquals(ItemStatus.REVOKED, unused.getStatus());
        assertEquals(ItemStatus.REVOKED, equipped.getStatus());
        assertNull(equipped.getReservedChallengeId());
        assertNull(equipped.getConsumedChallengeId());
    }

    @Test
    void revokeRejectsAReservedItem() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("challenge-1");

        assertThrows(IllegalStateException.class, item::revoke);
        assertEquals(ItemStatus.RESERVED, item.getStatus());
    }

    @Test
    void aRevokedItemNeverChangesStateAgain() {
        InventoryItemEntity item = available(2);
        item.revoke();

        assertThrows(IllegalStateException.class, item::revoke);
        assertThrows(IllegalStateException.class, () -> item.equip(EquipmentRow.PRACTICAL));
        assertThrows(IllegalStateException.class, item::unequip);
        assertThrows(IllegalStateException.class, () -> item.reserve("challenge-1"));
    }

    @Test
    void unequipMovesEquippedToAvailable() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.PRACTICAL);
        item.unequip();
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
    }

    @Test
    void unequipRejectsNonEquipped() {
        assertThrows(IllegalStateException.class, available(2)::unequip);
    }

    @Test
    void reserveMovesEquippedToReservedWithChallenge() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("chl-1");
        assertEquals(ItemStatus.RESERVED, item.getStatus());
        assertEquals("chl-1", item.getReservedChallengeId());
    }

    @Test
    void reserveRejectsNonEquipped() {
        assertThrows(IllegalStateException.class, () -> available(2).reserve("chl-1"));
    }

    @Test
    void releaseReturnsReservedToAvailableWithoutDecrement() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("chl-1");
        item.release();
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertEquals(2, item.getRemainingUses());
        assertNull(item.getReservedChallengeId());
    }

    @Test
    void resolveConsumesLastChargeIntoTerminalState() {
        InventoryItemEntity item = available(1);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("chl-1");
        boolean consumed = item.resolve("chl-1", true, Instant.now());
        assertTrue(consumed);
        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        assertEquals(0, item.getRemainingUses());
        assertEquals("chl-1", item.getConsumedChallengeId());
        assertNotNull(item.getConsumedDatetime());
        assertNull(item.getReservedChallengeId());
    }

    @Test
    void resolveWithRemainingChargesReturnsToItsRow() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("chl-1");
        boolean consumed = item.resolve("chl-1", true, Instant.now());
        assertFalse(consumed);
        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(EquipmentRow.PRACTICAL, item.getEquippedRow());
        assertEquals(1, item.getRemainingUses());
        assertNull(item.getConsumedChallengeId());
        assertNull(item.getReservedChallengeId());
    }

    @Test
    void resolveWithoutConsumptionReturnsToItsRow() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("chl-1");
        boolean consumed = item.resolve("chl-1", false, Instant.now());
        assertFalse(consumed);
        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(EquipmentRow.PRACTICAL, item.getEquippedRow());
        assertEquals(2, item.getRemainingUses());
        assertNull(item.getConsumedChallengeId());
    }

    @Test
    void consumedIsTerminal() {
        InventoryItemEntity item = available(1);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("chl-1");
        item.resolve("chl-1", true, Instant.now());
        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        assertThrows(IllegalStateException.class, () -> item.equip(EquipmentRow.PRACTICAL));
        assertThrows(IllegalStateException.class, item::unequip);
        assertThrows(IllegalStateException.class, item::release);
        assertThrows(IllegalStateException.class, () -> item.reserve("chl-2"));
        assertThrows(IllegalStateException.class, () -> item.resolve("chl-2", true, Instant.now()));
    }

    @Test
    void resolveRejectsNonReserved() {
        assertThrows(IllegalStateException.class, () -> available(2).resolve("chl-1", true, Instant.now()));
    }

    @Test
    void resolveRejectsADifferentChallengeThanTheReservedOneAndChangesNothing() {
        InventoryItemEntity item = available(1);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("chl-1");

        assertThrows(IllegalStateException.class, () -> item.resolve("chl-2", true, Instant.now()));
        assertThrows(IllegalStateException.class, () -> item.resolve("chl-2", false, Instant.now()));

        assertEquals(ItemStatus.RESERVED, item.getStatus());
        assertEquals("chl-1", item.getReservedChallengeId());
        assertEquals(1, item.getRemainingUses());
        assertNull(item.getConsumedChallengeId());
    }

    @Test
    void markInactiveAndMarkActiveOnlyToggleTheFlagAndAreIdempotent() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.PRACTICAL);

        item.markInactive();
        item.markInactive();
        assertFalse(item.isActive());
        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(2, item.getRemainingUses());

        item.markActive();
        item.markActive();
        assertTrue(item.isActive());
        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
    }

    // ------------------------------------------------------------ time based (tpi-accounting#447)

    @Test
    void createRejectsAMissingMaxCharges() {
        assertThrows(IllegalArgumentException.class, () -> InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat", "Boost", "BOOST_XP", "BOOST_XP", ApplicableChallengeScope.ALL, "ord-1", null, null, null, null,
                        InventoryItemFixtures.BOOST_MULTIPLIER, true)));
    }

    @Test
    void createTimeBasedHasADurationAndNoCharges() {
        InventoryItemEntity item = timeBased(60);

        assertTrue(item.isTimeBased());
        assertNull(item.getMaxCharges());
        assertNull(item.getRemainingUses());
        assertEquals(Integer.valueOf(60), item.getDurationMinutes());
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertNull(item.getExpiresAt(), "expires_at is null until the item is first equipped");
    }

    @Test
    void isExpiredAtReturnsFalseWhenExpiresAtIsNull() {
        InventoryItemEntity item = timeBased(60);
        assertFalse(item.isExpiredAt(Instant.now()));
        assertFalse(item.isExpiredAt(Instant.MAX));
    }

    @Test
    void firstEquipOfTimeBasedItemSetsExpiresAtToNowPlusDuration() {
        InventoryItemEntity item = timeBased(60);
        Instant now = Instant.parse("2026-11-22T20:00:00Z");

        item.equip(EquipmentRow.PRACTICAL, now);

        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(EquipmentRow.PRACTICAL, item.getEquippedRow());
        assertEquals(now.plus(java.time.Duration.ofMinutes(60)), item.getExpiresAt());
    }

    @Test
    void firstEquipOfTimeBasedItemWithoutNowThrowsIllegalArgumentException() {
        InventoryItemEntity item = timeBased(60);
        assertThrows(IllegalArgumentException.class, () -> item.equip(EquipmentRow.PRACTICAL));
    }

    @Test
    void subsequentTransitionsKeepExpiresAtUnchanged() {
        InventoryItemEntity item = timeBased(60);
        Instant start = Instant.parse("2026-11-22T20:00:00Z");
        Instant expectedExpiry = start.plus(java.time.Duration.ofMinutes(60));

        item.equip(EquipmentRow.PRACTICAL, start);
        assertEquals(expectedExpiry, item.getExpiresAt());

        // unequip
        item.unequip();
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertEquals(expectedExpiry, item.getExpiresAt(), "unequip must not touch expiresAt");

        // re-equip with later instant
        item.equip(EquipmentRow.THEORETICAL, start.plus(java.time.Duration.ofMinutes(15)));
        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(expectedExpiry, item.getExpiresAt(), "re-equip must not reset expiresAt");

        // moveTo
        item.moveTo(EquipmentRow.ALL_CHALLENGES);
        assertEquals(expectedExpiry, item.getExpiresAt(), "moveTo must not touch expiresAt");

        // reserve
        item.reserve("chl-1");
        assertEquals(ItemStatus.RESERVED, item.getStatus());
        assertEquals(expectedExpiry, item.getExpiresAt(), "reserve must not touch expiresAt");

        // release
        item.release();
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertEquals(expectedExpiry, item.getExpiresAt(), "release must not touch expiresAt");

        // re-equip and restoreEquipment
        item.equip(EquipmentRow.PRACTICAL, start.plus(java.time.Duration.ofMinutes(30)));
        item.reserve("chl-2");
        item.restoreEquipment();
        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(expectedExpiry, item.getExpiresAt(), "restoreEquipment must not touch expiresAt");
    }

    @Test
    void itemsWithChargesAreUntouchedByEquipClock() {
        InventoryItemEntity item = available(2);
        assertNull(item.getDurationMinutes());
        assertNull(item.getExpiresAt());
        assertFalse(item.isExpiredAt(Instant.now()));

        item.equip(EquipmentRow.PRACTICAL);
        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertNull(item.getExpiresAt());
        assertFalse(item.isExpiredAt(Instant.now()));

        item.unequip();
        assertNull(item.getExpiresAt());

        item.equip(EquipmentRow.THEORETICAL, Instant.now());
        assertNull(item.getExpiresAt());
        assertEquals(2, item.getRemainingUses());
    }

    @Test
    void anItemWithChargesIsNotTimeBased() {
        InventoryItemEntity item = available(2);

        assertFalse(item.isTimeBased());
        assertNull(item.getDurationMinutes());
        assertNull(item.getExpiresAt());
    }

    @Test
    void createTimeBasedRejectsChargesAndANonPositiveDuration() {
        ItemSnapshot withCharges = new ItemSnapshot("cat", "Boost", "BOOST_XP", "BOOST_XP", ApplicableChallengeScope.ALL, "ord-1", 2, null,
                null, null, InventoryItemFixtures.BOOST_MULTIPLIER, true);

        assertThrows(IllegalArgumentException.class,
                () -> InventoryItemEntity.createTimeBased(ACCOUNT, "system", withCharges, 60));
        assertThrows(IllegalArgumentException.class, () -> timeBased(0));
        assertThrows(IllegalArgumentException.class, () -> timeBased(-1));
    }

    @Test
    void aTimeBasedItemHasNoChargesToGiveBackOrToSpendByRectification() {
        InventoryItemEntity reserved = timeBased(60);
        reserved.equip(EquipmentRow.PRACTICAL, Instant.now());
        reserved.reserve("chl-1");

        assertThrows(IllegalStateException.class, () -> timeBased(60).restoreCharge());
        assertThrows(IllegalStateException.class, () -> timeBased(60).spendChargeForRectification("chl-1"));
        assertEquals(ItemStatus.RESERVED, reserved.getStatus());
    }

    private static InventoryItemEntity timeBased(int minutes) {
        return InventoryItemEntity.createTimeBased(ACCOUNT, "system",
                new ItemSnapshot("cat-item-2", "Boost", "BOOST_XP", "BOOST_XP", ApplicableChallengeScope.ALL, "ord-2", null, null, null,
                        null, InventoryItemFixtures.BOOST_MULTIPLIER, true), minutes);
    }

    private static InventoryItemEntity available(int maxCharges) {
        return InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-item-1", "Shield", "SHIELD", "ABSORB_FAILURE",
                        ApplicableChallengeScope.ALL, "ord-1", maxCharges, null, null, null, null, true));
    }

    // ---------------------------------------------------------------- restoreCharge

    private static InventoryItemEntity consumed() {
        InventoryItemEntity item = available(1);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("chl-1");
        item.resolve("chl-1", true, Instant.now());
        return item;
    }

    @Test
    void restoreChargeBringsAConsumedItemBackToAvailableAndForgetsTheAttempt() {
        InventoryItemEntity item = consumed();
        assertEquals(ItemStatus.CONSUMED, item.getStatus());

        item.restoreCharge();

        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertEquals(1, item.getRemainingUses());
        assertNull(item.getConsumedChallengeId());
        assertNull(item.getConsumedDatetime());
    }

    @Test
    void restoreChargeKeepsTheStatusOfAnItemThatStillHadCharges() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("chl-1");
        item.resolve("chl-1", true, Instant.now());
        assertEquals(1, item.getRemainingUses());

        item.restoreCharge();

        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(2, item.getRemainingUses());
    }

    @Test
    void restoreChargeLeavesAnItemReservedByALaterAttemptReserved() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("chl-1");
        item.resolve("chl-1", true, Instant.now());
        item.reserve("chl-2");

        item.restoreCharge();

        assertEquals(ItemStatus.RESERVED, item.getStatus());
        assertEquals("chl-2", item.getReservedChallengeId());
        assertEquals(2, item.getRemainingUses());
    }

    @Test
    void restoreChargeNeverPassesMaxCharges() {
        assertThrows(IllegalStateException.class, () -> available(2).restoreCharge());
    }

    @Test
    void aRevokedItemDoesNotGetACharge() {
        InventoryItemEntity item = available(2);
        item.revoke();

        assertThrows(IllegalStateException.class, item::restoreCharge);
        assertEquals(ItemStatus.REVOKED, item.getStatus());
    }

    // ---------------------------------------------------------------- spendChargeForRectification

    @Test
    void spendChargeForRectificationKeepsAnItemWithChargesLeftAvailable() {
        InventoryItemEntity item = available(2);

        boolean consumed = item.spendChargeForRectification("chl-1");

        assertFalse(consumed);
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertEquals(1, item.getRemainingUses());
        assertNull(item.getConsumedChallengeId());
    }

    @Test
    void spendChargeForRectificationOnTheLastChargeConsumesTheItemAndRemembersTheAttempt() {
        InventoryItemEntity item = available(1);
        item.equip(EquipmentRow.PRACTICAL);

        boolean consumed = item.spendChargeForRectification("chl-1");

        assertTrue(consumed);
        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        assertEquals(0, item.getRemainingUses());
        assertEquals("chl-1", item.getConsumedChallengeId());
        assertNotNull(item.getConsumedDatetime());
    }

    @Test
    void spendChargeForRectificationRefusesAnItemReservedByThatAttemptConsumedOrRevoked() {
        InventoryItemEntity reserved = available(2);
        reserved.equip(EquipmentRow.PRACTICAL);
        reserved.reserve("chl-2");
        InventoryItemEntity revoked = available(2);
        revoked.revoke();

        assertThrows(IllegalStateException.class, () -> reserved.spendChargeForRectification("chl-2"));
        assertThrows(IllegalStateException.class, () -> consumed().spendChargeForRectification("chl-2"));
        assertThrows(IllegalStateException.class, () -> revoked.spendChargeForRectification("chl-2"));
    }

    @Test
    void spendChargeForRectificationKeepsTheReservationOfAnotherAttemptWhileChargesRemain() {
        InventoryItemEntity item = available(2);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("chl-next");

        boolean consumed = item.spendChargeForRectification("chl-1");

        assertFalse(consumed);
        assertEquals(ItemStatus.RESERVED, item.getStatus());
        assertEquals(1, item.getRemainingUses());
        assertEquals("chl-next", item.getReservedChallengeId());
        assertEquals(EquipmentRow.PRACTICAL, item.getEquippedRow());
    }

    @Test
    void spendChargeForRectificationOnTheLastChargeTakesTheItemOutOfTheOtherReservation() {
        InventoryItemEntity item = available(1);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("chl-next");

        boolean consumed = item.spendChargeForRectification("chl-1");

        assertTrue(consumed);
        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        assertEquals("chl-1", item.getConsumedChallengeId());
        assertNull(item.getReservedChallengeId());
        assertNull(item.getEquippedRow());
    }

    @Test
    void aChargeSpentForARectificationCanComeBackLikeAnyOther() {
        InventoryItemEntity item = available(1);
        item.spendChargeForRectification("chl-1");
        assertEquals(ItemStatus.CONSUMED, item.getStatus());

        item.restoreCharge();

        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertEquals(1, item.getRemainingUses());
        assertNull(item.getConsumedChallengeId());
    }
}
