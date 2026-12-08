package ar.edu.utn.frc.tup.p4.repositories.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * Read projection of one instance for the item history, in any state.
 * @param itemInstanceId stable instance identifier
 * @param itemName denormalized item name
 * @param itemType denormalized item type
 * @param status current lifecycle state
 * @param orderId purchase order that originated the instance
 * @param consumedChallengeId challenge that consumed it, null unless CONSUMED
 * @param consumedDatetime when it was consumed, null unless CONSUMED
 * @param createdDatetime creation audit timestamp
 */
@SuppressWarnings("PMD.CommentSize")
public record InventoryItemHistoryView(UUID itemInstanceId, String itemName, String itemType,
                                       ItemStatus status, String orderId, String consumedChallengeId,
                                       Instant consumedDatetime, Instant createdDatetime) {
}
