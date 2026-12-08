package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.messaging.ReplyEventIds;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** The event_id of a reply is derived, never random. */
class ReplyEventIdsTest {

    @Test
    @DisplayName("the same type and incoming id give the same reply id")
    void isStable() {
        assertEquals(ReplyEventIds.of("LIFE_PURCHASE_REJECTED", "evt-1"),
                ReplyEventIds.of("LIFE_PURCHASE_REJECTED", "evt-1"));
    }

    @Test
    @DisplayName("another incoming id or another type gives another reply id")
    void differs() {
        assertNotEquals(ReplyEventIds.of("LIFE_PURCHASE_REJECTED", "evt-1"),
                ReplyEventIds.of("LIFE_PURCHASE_REJECTED", "evt-2"));
        assertNotEquals(ReplyEventIds.of("LIFE_PURCHASE_REJECTED", "evt-1"),
                ReplyEventIds.of("ITEM_CREDIT_FAILED", "evt-1"));
    }

    @Test
    @DisplayName("inventory events derive their ids with the same rule")
    void inventoryDelegatesToTheSameRule() {
        assertEquals(ReplyEventIds.of("ITEM_CREDIT_FAILED", "evt-1"),
                InventoryEventIds.of("ITEM_CREDIT_FAILED", "evt-1"));
        assertEquals(ReplyEventIds.of("ITEM_CONSUMED", "item", "attempt"),
                InventoryEventIds.of("ITEM_CONSUMED", "item", "attempt"));
        assertNotEquals(ReplyEventIds.of("ITEM_CONSUMED", "a", "b:c"),
                ReplyEventIds.of("ITEM_CONSUMED", "a:b", "c"));
    }
}
