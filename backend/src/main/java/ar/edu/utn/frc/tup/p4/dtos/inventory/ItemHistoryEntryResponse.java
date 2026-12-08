package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.UUID;

/**
 * One instance of the item history, in any state.
 * @param itemInstanceId identifier of the instance
 * @param itemName denormalized item name
 * @param itemType denormalized item type
 * @param status current lifecycle state
 * @param orderId purchase order that originated the instance
 * @param consumedChallengeId challenge that consumed it, null unless CONSUMED
 * @param consumedDatetime when it was consumed, null unless CONSUMED
 * @param createdDatetime when the instance was credited
 */
@SuppressWarnings("PMD.CommentSize")
public record ItemHistoryEntryResponse(
        @JsonProperty("item_instance_id") UUID itemInstanceId,
        @JsonProperty("item_name") String itemName,
        @JsonProperty("item_type") String itemType,
        ItemStatus status,
        @JsonProperty("order_id") String orderId,
        @JsonProperty("consumed_challenge_id") String consumedChallengeId,
        @JsonProperty("consumed_datetime") Instant consumedDatetime,
        @JsonProperty("created_datetime") Instant createdDatetime) {
}
