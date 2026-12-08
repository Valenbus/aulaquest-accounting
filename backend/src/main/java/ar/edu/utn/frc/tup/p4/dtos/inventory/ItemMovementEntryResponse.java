package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.UUID;

/**
 * One movement of the item ledger (inventory_item_transitions): a purchase, a
 * spent or returned charge, or a revocation.
 * @param id identifier of the movement
 * @param itemInstanceId item that moved
 * @param itemName denormalized item name
 * @param itemType denormalized item type
 * @param movementType what happened to the item
 * @param remainingUsesAfter charges the item had left after the movement; null in a time based item
 * @param maxCharges charges the item was bought with; null in a time based item
 * @param challengeId attempt that caused it; null in ACQUIRED and REVOKED
 * @param orderId purchase order of the item
 * @param createdDatetime when it happened
 */
@SuppressWarnings("PMD.CommentSize")
public record ItemMovementEntryResponse(
        UUID id,
        @JsonProperty("item_instance_id") UUID itemInstanceId,
        @JsonProperty("item_name") String itemName,
        @JsonProperty("item_type") String itemType,
        @JsonProperty("movement_type") ItemTransitionType movementType,
        @JsonProperty("remaining_uses_after") Integer remainingUsesAfter,
        @JsonProperty("max_charges") Integer maxCharges,
        @JsonProperty("challenge_id") String challengeId,
        @JsonProperty("order_id") String orderId,
        @JsonProperty("created_datetime") Instant createdDatetime) {
}
