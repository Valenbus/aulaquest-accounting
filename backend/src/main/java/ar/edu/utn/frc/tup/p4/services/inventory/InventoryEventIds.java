package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.services.messaging.ReplyEventIds;

/**
 * Builds the envelope identifier of outgoing inventory events. It is derived
 * from what identifies the fact being announced, never random, so a retry or
 * a replay of the same fact carries the same eventId and the consumer can
 * deduplicate it.
 */
public final class InventoryEventIds {

    /** Utility class, never instantiated. */
    private InventoryEventIds() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Derives a stable event identifier.
     * @param eventType type of the outgoing event
     * @param identifyingParts values that identify the fact, such as the id
     *                         of the command being answered
     * @return the same identifier for the same type and parts, on every call
     */
    public static String of(String eventType, String... identifyingParts) {
        return ReplyEventIds.of(eventType, identifyingParts);
    }
}
