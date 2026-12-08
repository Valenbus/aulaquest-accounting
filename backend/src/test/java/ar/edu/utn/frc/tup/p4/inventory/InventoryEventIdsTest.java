package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** Outgoing event ids are derived from the fact they announce, never random. */
class InventoryEventIdsTest {

    @Test
    void sameEventTypeAndPartsAlwaysGiveTheSameId() {
        assertEquals(InventoryEventIds.of("ITEM_EQUIP_RESULT", "evt-1"),
                InventoryEventIds.of("ITEM_EQUIP_RESULT", "evt-1"));
    }

    @Test
    void differentPartsGiveDifferentIds() {
        assertNotEquals(InventoryEventIds.of("ITEM_EQUIP_RESULT", "evt-1"),
                InventoryEventIds.of("ITEM_EQUIP_RESULT", "evt-2"));
    }

    @Test
    void differentEventTypesForTheSamePartsGiveDifferentIds() {
        assertNotEquals(InventoryEventIds.of("ITEM_EQUIP_RESULT", "evt-1"),
                InventoryEventIds.of("ITEM_UNEQUIP_RESULT", "evt-1"));
    }

    @Test
    void partsAreNotAmbiguousWhenTheyAreSplitDifferently() {
        assertNotEquals(InventoryEventIds.of("ITEM_CONSUMED", "a", "b:c"),
                InventoryEventIds.of("ITEM_CONSUMED", "a:b", "c"));
    }

    @Test
    void resultIsAWellFormedUuid() {
        assertDoesNotThrow(() -> UUID.fromString(InventoryEventIds.of("ITEM_CONSUMED", "item", "chl-1")));
    }
}
