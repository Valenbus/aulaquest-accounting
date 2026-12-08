package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The expiry of a time based item that nobody reserved (tpi-accounting#447, PR C), in the entity. */
class InventoryItemExpireTest {

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final Instant END = Instant.parse("2026-11-06T12:00:00Z");

    @Test
    @DisplayName("an AVAILABLE time based item that ended becomes CONSUMED with no challenge and no charges")
    void anAvailableItemExpires() {
        InventoryItemEntity item = timeBased(END);
        Instant now = END.plusSeconds(1);

        item.expire(now);

        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        assertNull(item.getConsumedChallengeId());
        assertEquals(now, item.getConsumedDatetime(), "when Accounting recorded it; the end stays in expiresAt");
        assertEquals(END, item.getExpiresAt());
        assertNull(item.getEquippedRow());
        assertNull(item.getReservedChallengeId());
        assertNull(item.getMaxCharges());
        assertNull(item.getRemainingUses());
    }

    @Test
    @DisplayName("an EQUIPPED item leaves its row when it expires")
    void anEquippedItemExpiresAndLeavesItsRow() {
        InventoryItemEntity item = timeBased(END);
        item.equip(EquipmentRow.PRACTICAL);

        item.expire(END.plusSeconds(1));

        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        assertNull(item.getEquippedRow());
    }

    @Test
    @DisplayName("the exact end instant already counts as expired")
    void theExactEndCountsAsExpired() {
        InventoryItemEntity item = timeBased(END);

        item.expire(END);

        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        assertEquals(END, item.getConsumedDatetime());
    }

    @Test
    @DisplayName("an item that has not ended is rejected and left as it was")
    void anItemThatHasNotEndedIsRejected() {
        InventoryItemEntity item = timeBased(END);

        assertThrows(IllegalStateException.class, () -> item.expire(END.minusMillis(1)));

        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertNull(item.getConsumedDatetime());
    }

    @Test
    @DisplayName("a RESERVED item is rejected: only the closure of its attempt ends it")
    void aReservedItemIsRejected() {
        InventoryItemEntity item = timeBased(END);
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("attempt-1");

        assertThrows(IllegalStateException.class, () -> item.expire(END.plusSeconds(1)));

        assertEquals(ItemStatus.RESERVED, item.getStatus());
        assertEquals("attempt-1", item.getReservedChallengeId());
    }

    @Test
    @DisplayName("a CONSUMED or REVOKED item is rejected")
    void aTerminalItemIsRejected() {
        InventoryItemEntity consumed = timeBased(END);
        consumed.expire(END);
        InventoryItemEntity revoked = timeBased(END);
        revoked.revoke();

        assertThrows(IllegalStateException.class, () -> consumed.expire(END.plusSeconds(1)));
        assertThrows(IllegalStateException.class, () -> revoked.expire(END.plusSeconds(1)));
    }

    @Test
    @DisplayName("an item with charges never expires, however late it is")
    void anItemWithChargesIsRejected() {
        InventoryItemEntity shield = InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL,
                        "ord-1", 2, null, null, null, null, true));

        assertFalse(shield.isTimeBased());
        assertThrows(IllegalStateException.class, () -> shield.expire(Instant.parse("2099-01-01T00:00:00Z")));

        assertEquals(ItemStatus.AVAILABLE, shield.getStatus());
        assertEquals(Integer.valueOf(2), shield.getRemainingUses());
    }

    @Test
    @DisplayName("the EXPIRED row has no challenge, spends no charge and counts no uses")
    void theExpiredRowHasNoChallengeNoChargeAndNoUses() {
        InventoryItemEntity item = timeBased(END);
        item.equip(EquipmentRow.THEORETICAL);
        item.expire(END);

        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.expired(UUID.randomUUID(), item,
                ItemStatus.EQUIPPED);

        assertEquals(ItemTransitionType.EXPIRED, row.getTransitionType());
        assertNull(row.getChallengeId());
        assertEquals(ItemStatus.EQUIPPED, row.getFromStatus());
        assertEquals(ItemStatus.CONSUMED, row.getToStatus());
        assertFalse(row.isChargeSpent());
        assertNull(row.getRemainingUsesAfter());
        assertTrue(row.isActive());
    }

    @Test
    @DisplayName("the EXPIRED row needs the status the item had before")
    void theExpiredRowNeedsTheStatusBefore() {
        InventoryItemEntity item = timeBased(END);
        item.expire(END);

        assertThrows(IllegalArgumentException.class,
                () -> InventoryItemTransitionEntity.expired(UUID.randomUUID(), item, null));
    }

    /** Time based item whose end is set by hand: the entity sets it only when it is persisted. */
    static InventoryItemEntity timeBased(Instant end) {
        InventoryItemEntity item = InventoryItemEntity.createTimeBased(ACCOUNT, "system",
                new ItemSnapshot("cat-boost", "Boost", "BOOST_XP", "BOOST_XP", ApplicableChallengeScope.ALL, UUID.randomUUID().toString(),
                        null, null, null, null, InventoryItemFixtures.BOOST_MULTIPLIER, true), 60);
        try {
            Field expiresAt = InventoryItemEntity.class.getDeclaredField("expiresAt");
            expiresAt.setAccessible(true);
            expiresAt.set(item, end);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return item;
    }
}
