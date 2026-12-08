package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;

import java.util.Objects;
import java.util.UUID;

/**
 * The hold is no longer PENDING, so it accepts no further transitions.
 * Not final: a subclass keeps the INVALID_HOLD_STATE reason
 * (see HoldExpiredException).
 */
public class InvalidHoldStateException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Hold that rejected the transition. */
    private final UUID holdId;

    /** State the hold was in. */
    private final HoldStatus currentStatus;

    /**
     * Creates the error for a hold that is not PENDING.
     * @param rejectingHoldId hold that rejected the transition
     * @param foundStatus state the hold was in
     */
    public InvalidHoldStateException(UUID rejectingHoldId, HoldStatus foundStatus) {
        this(rejectingHoldId, foundStatus, "Coin hold is not PENDING");
    }

    /**
     * Creates the error with its own message, for a more precise subclass.
     * @param rejectingHoldId hold that rejected the transition
     * @param foundStatus state the hold was in
     * @param message short explanation, without internal detail
     */
    protected InvalidHoldStateException(UUID rejectingHoldId, HoldStatus foundStatus, String message) {
        super(message);
        this.holdId = Objects.requireNonNull(rejectingHoldId, "holdId");
        this.currentStatus = Objects.requireNonNull(foundStatus, "currentStatus");
    }

    /** @return hold that rejected the transition */
    public UUID getHoldId() {
        return holdId;
    }

    /** @return state the hold was in */
    public HoldStatus getCurrentStatus() {
        return currentStatus;
    }
}
