package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionReason;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.CommandRejectedException;

import java.util.Objects;

/**
 * A hold command ended in a business rejection: a valid, terminal result, never
 * retried and not a technical failure. A one-hold command answers it with
 * HOLD_REJECTED; the collective charge, with COLLECTIVE_PURCHASE_REJECTED.
 */
public final class HoldCommandRejectedException extends CommandRejectedException {

    private static final long serialVersionUID = 1L;

    /** Code published in the reason field of the rejection reply. */
    private final HoldRejectionReason reason;

    /**
     * Creates a rejection.
     * @param rejectionReason code published in the rejection reply
     * @param message detail published in the rejection reply
     * @param cause domain exception that caused it, null for format errors
     */
    public HoldCommandRejectedException(HoldRejectionReason rejectionReason, String message, Throwable cause) {
        super(message, cause);
        this.reason = Objects.requireNonNull(rejectionReason, "reason");
    }

    /** @return code published in the reason field of the rejection reply */
    public HoldRejectionReason getReason() {
        return reason;
    }
}
