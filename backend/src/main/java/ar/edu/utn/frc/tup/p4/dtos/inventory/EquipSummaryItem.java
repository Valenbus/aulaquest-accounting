package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

/**
 * One item in the equipment summary that Roadmap shows.
 * @param itemInstanceId identifier of the instance
 * @param catalogItemId external catalog identifier of the offer
 * @param itemName denormalized item name
 * @param itemType denormalized item type
 * @param itemEffect denormalized item effect
 * @param applicableChallengeScope challenges it applies to: ALL, PRACTICAL_ONLY or THEORETICAL_ONLY
 * @param status current lifecycle state
 * @param maxCharges charges the instance was born with, always above zero
 * @param remainingUses charges left, never below zero
 * @param equippedRow row where it is equipped, null unless EQUIPPED or RESERVED
 * @param usableInExams whether the item also enters an exam; true means "also in exams" (tpi-market#352)
 */
@SuppressWarnings("PMD.CommentSize")
public record EquipSummaryItem(
        @JsonProperty("item_instance_id") UUID itemInstanceId,
        @JsonProperty("catalog_item_id") String catalogItemId,
        @JsonProperty("item_name") String itemName,
        @JsonProperty("item_type") String itemType,
        @JsonProperty("item_effect") String itemEffect,
        @JsonProperty("applicable_challenge_scope") ApplicableChallengeScope applicableChallengeScope,
        ItemStatus status,
        @JsonProperty("max_charges") int maxCharges,
        @JsonProperty("remaining_uses") int remainingUses,
        @JsonProperty("equipped_row") EquipmentRow equippedRow,
        @JsonProperty("usable_in_exams") boolean usableInExams) {
}
