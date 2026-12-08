package ar.edu.utn.frc.tup.archfixtures.boundaries.shared;

import java.util.UUID;

/** A shared type that only uses the JDK: allowed. */
public final class FixturePureShared {
    private FixturePureShared() {
    }

    public static UUID id() {
        return UUID.randomUUID();
    }
}
