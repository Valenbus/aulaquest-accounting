package ar.edu.utn.frc.tup.p4.exceptions.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;

import java.util.Objects;
import java.util.UUID;

/**
 * The life hold is no longer PENDING, so it accepts no further transitions.
 * Deliberately not named InvalidHoldStateException, which belongs to coin holds.
 */
public final class LifeHoldInvalidStateException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Hold that rejected the transition. */
    private final UUID lifeHoldId;

    /** State the hold was in. */
    private final LifeHoldStatus currentStatus;

    /**
     * Creates the error for a life hold that is not PENDING.
     * @param rejectingHoldId hold that rejected the transition
     * @param foundStatus state the hold was in
     */
    public LifeHoldInvalidStateException(UUID rejectingHoldId, LifeHoldStatus foundStatus) {
        super("Life hold is not PENDING");
        this.lifeHoldId = Objects.requireNonNull(rejectingHoldId, "lifeHoldId");
        this.currentStatus = Objects.requireNonNull(foundStatus, "currentStatus");
    }

    /** @return hold that rejected the transition */
    public UUID getLifeHoldId() {
        return lifeHoldId;
    }

    /** @return state the hold was in */
    public LifeHoldStatus getCurrentStatus() {
        return currentStatus;
    }
}
