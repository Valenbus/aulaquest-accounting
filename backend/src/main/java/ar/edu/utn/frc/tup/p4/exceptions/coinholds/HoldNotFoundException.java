package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

import java.util.Objects;
import java.util.UUID;

/** The requested coin hold does not exist. */
public final class HoldNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Identifier that was not found; null when the lookup was by order. */
    private final UUID holdId;

    /**
     * Creates the error for a missing hold.
     * @param missingHoldId identifier that was not found
     */
    public HoldNotFoundException(UUID missingHoldId) {
        super("Coin hold not found");
        this.holdId = Objects.requireNonNull(missingHoldId, "holdId");
    }

    private HoldNotFoundException() {
        super("Coin hold not found");
        this.holdId = null;
    }

    /**
     * Creates the error for an order of a student and cohort that has no hold.
     * The order is not in the message: it is the caller's input, not ours to echo.
     * @return the error, without a hold identifier
     */
    public static HoldNotFoundException forOrder() {
        return new HoldNotFoundException();
    }

    /** @return identifier that was not found, or null when the lookup was by order */
    public UUID getHoldId() {
        return holdId;
    }
}
