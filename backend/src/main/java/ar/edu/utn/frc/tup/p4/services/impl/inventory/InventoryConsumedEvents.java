package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryEventType;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConsumedPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConsumedReason;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Builds the ITEM_CONSUMED message of an item that reached CONSUMED, whether a
 * challenge ended it or the expiry job did. The caller appends it to the outbox.
 */
@SuppressWarnings("PMD.CommentSize") // one @param each
final class InventoryConsumedEvents {

    /** Routing key of inventory items, provisional until person 8 confirms. */
    private static final String AGGREGATE_TYPE = "INVENTORY_ITEM";
    /** Partition key separator shaped studentId:courseCohortId. */
    private static final String PARTITION_SEPARATOR = ":";

    private InventoryConsumedEvents() {
    }

    /**
     * Builds the ITEM_CONSUMED message; challengeId is null when none did.
     * @param mapper common mapper, it writes snake_case
     * @param item item already CONSUMED
     * @param studentId external student identifier
     * @param courseCohortId external cohort identifier
     * @param challengeId challenge that ended the item, or null
     * @param reason why it was consumed
     * @return the message for the outbox
     */
    static OutboxMessage message(ObjectMapper mapper, InventoryItemEntity item, String studentId,
                                          String courseCohortId, String challengeId, ItemConsumedReason reason) {
        ItemConsumedPayload payload = new ItemConsumedPayload(studentId, courseCohortId, item.getId(),
                item.getItemName(), item.getItemType(), challengeId, reason);
        // The item is consumed once, so the item plus the challenge identify the fact, or
        // the item plus the reason when no challenge did: a retry keeps its eventId.
        String eventId = InventoryEventIds.of(InventoryEventType.ITEM_CONSUMED.name(),
                item.getId().toString(), challengeId == null ? reason.name() : challengeId);
        return new OutboxMessage(eventId, AGGREGATE_TYPE, item.getId().toString(),
                studentId + PARTITION_SEPARATOR + courseCohortId, InventoryEventType.ITEM_CONSUMED.name(),
                serialize(mapper, payload));
    }

    private static String serialize(ObjectMapper mapper, Object payload) {
        try {
            return mapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize inventory event", e);
        }
    }
}
