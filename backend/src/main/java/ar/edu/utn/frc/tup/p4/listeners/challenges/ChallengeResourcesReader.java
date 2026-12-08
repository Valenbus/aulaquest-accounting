package ar.edu.utn.frc.tup.p4.listeners.challenges;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Reads resources.activeItem and the flags subtractLive and addLive of a
 * closure of Motor. A bad activeItem is an invalid field; a bad flag never
 * rejects: it is read as false and its name is kept to be audited.
 */
final class ChallengeResourcesReader {

    /** Invalid field: the ids of the items spent. */
    static final String RESOURCES_ACTIVE_ITEM = "resources.active_item";

    private ChallengeResourcesReader() {
    }

    /**
     * Reads the ids of the items spent.
     * @param node value of resources.activeItem, may be null
     * @param invalid invalid fields, receives resources.activeItem if it is bad
     * @return the ids, empty if absent, null or invalid
     */
    static List<UUID> readItems(JsonNode node, List<String> invalid) {
        if (isAbsent(node)) {
            return List.of();
        }
        List<UUID> ids = new ArrayList<>();
        boolean valid = node.isArray();
        if (valid) {
            for (JsonNode item : node) {
                UUID id = uuid(item);
                valid = valid && id != null;
                ids.add(id);
            }
        }
        if (!valid) {
            invalid.add(RESOURCES_ACTIVE_ITEM);
            return List.of();
        }
        return List.copyOf(ids);
    }

    /**
     * Reads a flag. Absent or null is false without a trace.
     * @param node value of the flag, may be null
     * @param name name of the flag, kept if its type is not boolean
     * @param unreadable names of the flags that came with another type
     * @return the flag, false if it is not a boolean
     */
    static boolean flag(JsonNode node, String name, List<String> unreadable) {
        if (isAbsent(node)) {
            return false;
        }
        if (!node.isBoolean()) {
            unreadable.add(name);
            return false;
        }
        return node.booleanValue();
    }

    private static UUID uuid(JsonNode item) {
        if (!item.isTextual()) {
            return null;
        }
        try {
            return UUID.fromString(item.asText());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isAbsent(JsonNode node) {
        return node == null || node.isNull();
    }
}
