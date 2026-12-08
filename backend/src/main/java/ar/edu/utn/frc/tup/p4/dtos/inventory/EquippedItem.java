package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One EQUIPPED item of an account; inventory only projects it.
 * @param itemInstanceId identifier of the equipped instance
 * @param equippedRow row where the student equipped it, which decides the challenges it enters
 * @param itemEffect what it does, free text (e.g. ABSORB_FAILURE)
 * @param createdDatetime when it was credited, to order a selection
 * @param remainingUses charges left, to order a selection; null if time based
 * @param multiplier factor of a boost; a boost without one is not selected
 * @param usableInExams whether it also enters an exam (tpi-market#352)
 */
@SuppressWarnings("PMD.CommentSize")
public record EquippedItem(UUID itemInstanceId, EquipmentRow equippedRow,
        String itemEffect, Instant createdDatetime, Integer remainingUses, BigDecimal multiplier,
        boolean usableInExams) {

    /**
     * Projects an EQUIPPED item for the selection of a reservation.
     * @param item the item, read by inventory
     * @return its projection
     */
    public static EquippedItem of(InventoryItemEntity item) {
        return new EquippedItem(item.getId(), item.getEquippedRow(), item.getItemEffect(),
                item.getCreatedDatetime(), item.getRemainingUses(), item.getMultiplier(),
                item.isUsableInExams());
    }
}
