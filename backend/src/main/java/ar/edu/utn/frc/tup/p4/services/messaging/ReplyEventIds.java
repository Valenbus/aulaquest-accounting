package ar.edu.utn.frc.tup.p4.services.messaging;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Builds the event_id of a reply from the event_id it answers, so answering the
 * same message twice leaves one reply and never a random one. The single rule
 * for lives and inventory: {@code InventoryEventIds} delegates here.
 */
public final class ReplyEventIds {

    /** Control character: no identifier contains it, so two keys never blur. */
    private static final String SEPARATOR = "\u0000";

    /** Utility class, never instantiated. */
    private ReplyEventIds() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Derives the event_id of a reply.
     * @param replyType type of the reply
     * @param identifyingParts event_id answered, plus any other part
     * @return the same id for the same type and parts
     */
    public static String of(String replyType, String... identifyingParts) {
        String key = replyType + SEPARATOR + String.join(SEPARATOR, identifyingParts);
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
