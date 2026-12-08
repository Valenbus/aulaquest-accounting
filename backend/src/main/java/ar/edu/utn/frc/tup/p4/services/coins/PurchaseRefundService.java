package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundCommand;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import java.util.Objects;

/**
 * Refund of a purchase that Market confirmed and could not deliver (#435, PURCHASE_REFUND_REQUESTED).
 * Joins the caller's transaction and never opens one: {@code PurchaseRefundProcessor} owns it,
 * with the idempotency and the reply. A business rule that refuses the refund throws
 * {@code PurchaseRefundRejectedException}.
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public interface PurchaseRefundService {

    /**
     * Refunds the debit that the confirmation of the hold left, or finds the refund made before.
     * @param command command with a readable identity
     * @return the reversal and the debit it compensates
     */
    Refund refund(PurchaseRefundCommand command);

    /**
     * Outcome of a refund.
     * @param reversal the COINS_REVERSAL entry
     * @param original the debit it compensates
     * @param alreadyRefunded true when the order had been refunded before and nothing was written now
     */
    record Refund(CoinsLedgerEntryEntity reversal, CoinsLedgerEntryEntity original, boolean alreadyRefunded) {

        /** Checks both entries. */
        public Refund {
            Objects.requireNonNull(reversal, "reversal");
            Objects.requireNonNull(original, "original");
        }
    }
}
