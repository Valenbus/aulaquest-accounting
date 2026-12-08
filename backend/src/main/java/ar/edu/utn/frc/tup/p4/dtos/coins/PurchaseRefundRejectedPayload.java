package ar.edu.utn.frc.tup.p4.dtos.coins;

import java.util.Objects;
import java.util.UUID;

/**
 * Payload of PURCHASE_REFUND_REJECTED, the negative reply of a purchase refund (#435). Nothing
 * was written: the hold stays COMMITTED and the debit stays in place.
 *
 * @param correlationId eventId of the command that is being answered
 * @param orderId order named by the command
 * @param holdId hold named by the command
 * @param reason stable rejection code
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public record PurchaseRefundRejectedPayload(String correlationId, UUID orderId, UUID holdId,
                                            PurchaseRefundRejectionReason reason) {

    /**
     * Checks that nothing is missing: a command without them goes to the DLT instead.
     * @param correlationId eventId of the command
     * @param orderId order named by the command
     * @param holdId hold named by the command
     * @param reason stable rejection code
     */
    public PurchaseRefundRejectedPayload {
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(holdId, "holdId");
        Objects.requireNonNull(reason, "reason");
    }
}
