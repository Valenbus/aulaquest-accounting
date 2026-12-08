package ar.edu.utn.frc.tup.p4.exceptions.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundRejectionReason;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.CommandRejectedException;
import java.util.Objects;

/**
 * A purchase refund refused by a business rule (#435): answered PURCHASE_REFUND_REJECTED with
 * its reason, never retried.
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public final class PurchaseRefundRejectedException extends CommandRejectedException {

    private static final long serialVersionUID = 1L;

    /** Code published in the reason field of the rejection reply. */
    private final PurchaseRefundRejectionReason reason;

    /**
     * Creates a rejection.
     * @param rejectionReason code to publish
     * @param message detail for the log, never a student identifier
     * @param cause domain exception that caused it, or null
     */
    public PurchaseRefundRejectedException(PurchaseRefundRejectionReason rejectionReason, String message,
                                           Throwable cause) {
        super(message, cause);
        this.reason = Objects.requireNonNull(rejectionReason, "reason");
    }

    /** @return code published in the reason field of the rejection reply */
    public PurchaseRefundRejectionReason getReason() {
        return reason;
    }
}
