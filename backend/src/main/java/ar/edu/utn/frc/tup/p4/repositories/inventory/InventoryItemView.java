package ar.edu.utn.frc.tup.p4.repositories.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Inventory-only read projection for account inventory queries.
 * @param itemInstanceId stable instance identifier
 * @param itemName denormalized item name
 * @param itemType denormalized item type
 * @param status current lifecycle state
 * @param createdDatetime creation audit timestamp
 * @param catalogItemId external catalog identifier of the offer
 * @param itemEffect denormalized item effect
 * @param applicableChallengeScope challenges the item applies to, never null
 * @param maxCharges charges the instance was born with, null in a time based item
 * @param remainingUses charges left, never above {@code maxCharges}, null in a time based item
 * @param durationMinutes duration in minutes for a time based item, null for items with charges
 * @param expiresAt when a time based item ends (tpi-accounting#447), null until activated or with charges
 * @param equippedRow row where it is equipped, null unless EQUIPPED or RESERVED
 * @param iconShape icon shape chosen in Mercado, null when the item has none (tpi-accounting#390)
 * @param iconVariant icon color chosen in Mercado, null when the item has none
 * @param usableInExams whether the item also enters an exam (tpi-market#352)
 */
@SuppressWarnings("PMD.CommentSize")
public record InventoryItemView(UUID itemInstanceId, String itemName, String itemType,
                                ItemStatus status, Instant createdDatetime, String catalogItemId,
                                String itemEffect, ApplicableChallengeScope applicableChallengeScope,
                                Integer maxCharges, Integer remainingUses, Integer durationMinutes,
                                Instant expiresAt, EquipmentRow equippedRow,
                                Integer iconShape, String iconVariant, boolean usableInExams) {
}
