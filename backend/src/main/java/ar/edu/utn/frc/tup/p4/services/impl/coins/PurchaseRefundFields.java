package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundRejectionReason;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.PurchaseRefundRejectedException;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;

/**
 * Checks the raw fields of a refund command (#435), before anything is
 * read from the database. Each bad value is a business rejection.
 */
final class PurchaseRefundFields {

    /** Length of coins_ledgers.description, where the reason is stored. */
    static final int MAX_REASON_LENGTH = CoinsLedgerEntryEntity.DESCRIPTION_MAX_LENGTH;

    /** Longest llm_order_status accepted: an opaque audit detail. */
    static final int MAX_LLM_ORDER_STATUS_LENGTH = 64;

    private PurchaseRefundFields() {
    }

    /**
     * Reads the amount Market charged.
     * @param amount raw value
     * @return the amount, positive
     */
    static BigDecimal requireAmount(JsonNode amount) {
        if (amount == null || !amount.isNumber() || amount.decimalValue().signum() <= 0) {
            throw rejection(PurchaseRefundRejectionReason.INVALID_AMOUNT,
                    "amount is required and has to be a positive number");
        }
        return amount.decimalValue();
    }

    /**
     * Reads the audit reason, which the reversal entry stores.
     * @param reason raw value
     * @return the reason, non-blank and within the column
     */
    static String requireReason(JsonNode reason) {
        if (reason == null || !reason.isTextual() || reason.asText().isBlank()
                || reason.asText().length() > MAX_REASON_LENGTH) {
            throw rejection(PurchaseRefundRejectionReason.INVALID_REASON,
                    "reason is required, non-blank and of up to " + MAX_REASON_LENGTH + " characters");
        }
        return reason.asText();
    }

    /**
     * Checks the optional state LLM reported; absent or null is valid.
     * @param status raw value
     */
    static void requireLlmOrderStatus(JsonNode status) {
        if (status == null || status.isNull()) {
            return;
        }
        if (!status.isTextual() || status.asText().isBlank()
                || status.asText().length() > MAX_LLM_ORDER_STATUS_LENGTH) {
            throw rejection(PurchaseRefundRejectionReason.INVALID_LLM_ORDER_STATUS,
                    "llm_order_status has to be non-blank text of up to " + MAX_LLM_ORDER_STATUS_LENGTH
                            + " characters");
        }
    }

    private static PurchaseRefundRejectedException rejection(PurchaseRefundRejectionReason reason, String detail) {
        return new PurchaseRefundRejectedException(reason, detail, null);
    }
}
