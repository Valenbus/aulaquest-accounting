package ar.edu.utn.frc.tup.p4.shared;

import java.util.regex.Pattern;

/**
 * The canonical text form of a UUID, shared by every reader of another team's
 * payload (#519, ARQ-05).
 */
public final class Uuids {

    /** Canonical 8-4-4-4-12 UUID; UUID.fromString accepts shorter forms. */
    private static final Pattern UUID_FORMAT = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private Uuids() {
    }

    /**
     * Checks the canonical UUID text format.
     * @param value candidate text
     * @return whether it is a canonical UUID
     */
    public static boolean isUuid(String value) {
        return value != null && UUID_FORMAT.matcher(value).matches();
    }
}
