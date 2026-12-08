package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import java.util.Objects;

/**
 * Envelope data of one collective charge, for idempotency and correlation.
 *
 * @param eventId command eventId, UUID; also the correlationId of the reply
 * @param eventType event type, registered as is in processed_events
 * @param producer service that published the command
 */
public record CollectiveChargeContext(String eventId, String eventType, String producer) {

    /**
     * Rejects an incomplete context: every field reaches the idempotency row.
     * @param eventId command eventId
     * @param eventType event type of the envelope
     * @param producer service that published the command
     */
    public CollectiveChargeContext {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(producer, "producer");
    }
}
