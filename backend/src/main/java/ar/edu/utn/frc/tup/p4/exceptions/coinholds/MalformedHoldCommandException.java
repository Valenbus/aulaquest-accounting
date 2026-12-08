package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionTarget;

import java.util.Objects;

/**
 * A registrable hold command carries malformed data.
 * It is answered with HOLD_REJECTED/MALFORMED_COMMAND, never retried.
 */
public final class MalformedHoldCommandException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Where the rejection row goes. */
    private final transient HoldRejectionTarget target;

    /**
     * Creates the format error.
     * @param message detail published in HOLD_REJECTED
     * @param rejectionTarget where the rejection row goes
     * @param cause parse failure, null when none
     */
    public MalformedHoldCommandException(String message, HoldRejectionTarget rejectionTarget, Throwable cause) {
        super(message, cause);
        this.target = Objects.requireNonNull(rejectionTarget, "target");
    }

    /** @return where the rejection row goes */
    public HoldRejectionTarget getTarget() {
        return target;
    }
}
