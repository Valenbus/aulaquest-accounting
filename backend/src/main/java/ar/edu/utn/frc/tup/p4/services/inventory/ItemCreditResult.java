package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;

/**
 * What crediting an ITEM_CONFIRMED did.
 * @param item the instance created, or the one that already existed for the order
 * @param outcome whether the instance is new, a repeated order or a mismatch
 */
public record ItemCreditResult(InventoryItemEntity item, Outcome outcome) {

    /** How the credit ended. */
    public enum Outcome {
        /** A new AVAILABLE instance was created and ITEM_CREDITED emitted. */
        CREDITED,
        /** The order already had its instance: nothing was created. */
        DUPLICATE
    }
}
