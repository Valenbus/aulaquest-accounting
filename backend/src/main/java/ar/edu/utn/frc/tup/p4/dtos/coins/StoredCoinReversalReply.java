package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;

/**
 * Reply to a reversal request as saved in processed_events.result_payload. It keeps the
 * eventId it was published with, so a request delivered again resends the very same
 * message instead of a new one: the receiver deduplicates by eventId.
 * @param eventId eventId of the published reply
 * @param eventType COIN_LEDGER_REVERSAL_COMPLETED or COIN_LEDGER_REVERSAL_REJECTED
 * @param aggregateType routing key of the outbox row
 * @param aggregateId aggregate identifier of the outbox row
 * @param partitionKey Kafka key of the outbox row
 * @param payload business payload as raw JSON
 */
@SuppressWarnings("PMD.CommentSize") // required @param tags exceed 6 lines
public record StoredCoinReversalReply(String eventId, String eventType, String aggregateType, String aggregateId,
                                      String partitionKey, String payload) {

    /**
     * Captures the reply exactly as it was written to the outbox.
     * @param message outbox row of the reply
     * @return reply ready to be saved as result_payload
     */
    public static StoredCoinReversalReply of(OutboxMessage message) {
        return new StoredCoinReversalReply(message.getEventId(), message.getEventType(), message.getAggregateType(),
                message.getAggregateId(), message.getPartitionKey(), message.getPayload());
    }

    /**
     * Rebuilds the outbox row of the saved reply, with its original eventId.
     * @return the message to resend
     */
    public OutboxMessage toMessage() {
        return new OutboxMessage(eventId, aggregateType, aggregateId, partitionKey, eventType, payload);
    }
}
