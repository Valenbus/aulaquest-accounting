package ar.edu.utn.frc.tup.p4.dtos.challenges;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

/**
 * One item transition of the attempt; item fields are the purchase copy.
 *
 * @param sequence position from 1
 * @param occurredAt UTC instant
 * @param itemInstanceId item
 * @param itemName name
 * @param itemType type
 * @param itemEffect effect
 * @param iconShape shape
 * @param iconVariant variant
 * @param transitionType kind
 * @param chargeSpent charge spent
 * @param remainingUsesAfter charges left
 * @param maxCharges ceiling
 * @param resultRevision rectification revision
 */
@SuppressWarnings("PMD.CommentSize")
public record ItemEffectEntry(
        int sequence,
        @JsonProperty("occurred_at") Instant occurredAt,
        @JsonProperty("item_instance_id") String itemInstanceId,
        @JsonProperty("item_name") String itemName,
        @JsonProperty("item_type") String itemType,
        @JsonProperty("item_effect") String itemEffect,
        @JsonProperty("icon_shape") Integer iconShape,
        @JsonProperty("icon_variant") String iconVariant,
        @JsonProperty("transition_type") String transitionType,
        @JsonProperty("charge_spent") boolean chargeSpent,
        @JsonProperty("remaining_uses_after") Integer remainingUsesAfter,
        @JsonProperty("max_charges") Integer maxCharges,
        @JsonProperty("result_revision") Integer resultRevision) {
}
