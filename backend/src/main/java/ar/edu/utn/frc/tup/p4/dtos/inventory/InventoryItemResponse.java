package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.UUID;

/**
 * One item the student owns, as shown by the inventory query.
 * @param itemInstanceId identifier of the instance
 * @param catalogItemId Market offer the instance was bought from
 * @param itemName denormalized item name
 * @param itemType denormalized item type
 * @param itemEffect denormalized item effect, for example ABSORB_FAILURE
 * @param applicableChallengeScope challenges the item applies to: ALL, PRACTICAL_ONLY or THEORETICAL_ONLY
 * @param status current lifecycle state
 * @param createdDatetime when the instance was credited
 * @param maxCharges charges the instance was born with, above zero; null in a time based item
 * @param remainingUses charges left, never below zero; null in a time based item
 * @param durationMinutes minutes the item lasts upon equipping (tpi-accounting#447); null for items with charges
 * @param expiresAt when a time based item ends (tpi-accounting#447); null until activated and null with charges
 * @param equippedRow row where it is equipped, null unless EQUIPPED or RESERVED
 * @param iconShape icon shape chosen in Mercado, null when the item has none (tpi-accounting#390)
 * @param iconVariant icon color chosen in Mercado, null when the item has none
 * @param usableInExams whether the item also enters an exam; true means "also in exams" (tpi-market#352)
 */
@SuppressWarnings("PMD.CommentSize")
public record InventoryItemResponse(
        @JsonProperty("item_instance_id") UUID itemInstanceId,
        @JsonProperty("catalog_item_id") String catalogItemId,
        @JsonProperty("item_name") String itemName,
        @JsonProperty("item_type") String itemType,
        @JsonProperty("item_effect") String itemEffect,
        @JsonProperty("applicable_challenge_scope") ApplicableChallengeScope applicableChallengeScope,
        ItemStatus status,
        @JsonProperty("created_datetime") Instant createdDatetime,
        @JsonProperty("max_charges") Integer maxCharges,
        @JsonProperty("remaining_uses") Integer remainingUses,
        @JsonProperty("duration_minutes") Integer durationMinutes,
        @JsonProperty("expires_at") Instant expiresAt,
        @JsonProperty("equipped_row") EquipmentRow equippedRow,
        @JsonProperty("icon_shape") Integer iconShape,
        @JsonProperty("icon_variant") String iconVariant,
        @JsonProperty("usable_in_exams") boolean usableInExams) {
}
