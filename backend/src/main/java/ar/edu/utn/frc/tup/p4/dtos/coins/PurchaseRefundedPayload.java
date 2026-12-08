package ar.edu.utn.frc.tup.p4.dtos.coins;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * Payload of PURCHASE_REFUNDED, the positive reply of a purchase refund (#435). A second request
 * for an order already refunded gets this same payload, with the same reversal entry.
 *
 * @param correlationId eventId of the command that is being answered
 * @param orderId order of the refunded purchase
 * @param holdId hold that had been charged
 * @param studentId student who got the coins back
 * @param courseId cohort of the account
 * @param amount coins given back, positive
 * @param reversalEntryId id of the COINS_REVERSAL entry
 * @param originalEntryId id of the debit it reverses
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public record PurchaseRefundedPayload(String correlationId, UUID orderId, UUID holdId, String studentId,
                                      String courseId, BigDecimal amount, UUID reversalEntryId,
                                      UUID originalEntryId) {

    /**
     * Checks that nothing is missing: every field is part of the published contract.
     * @param correlationId eventId of the command
     * @param orderId order of the refunded purchase
     * @param holdId hold that had been charged
     * @param studentId student who got the coins back
     * @param courseId cohort of the account
     * @param amount coins given back
     * @param reversalEntryId id of the COINS_REVERSAL entry
     * @param originalEntryId id of the reverted debit
     */
    public PurchaseRefundedPayload {
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(holdId, "holdId");
        Objects.requireNonNull(studentId, "studentId");
        Objects.requireNonNull(courseId, "courseId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(reversalEntryId, "reversalEntryId");
        Objects.requireNonNull(originalEntryId, "originalEntryId");
    }
}
