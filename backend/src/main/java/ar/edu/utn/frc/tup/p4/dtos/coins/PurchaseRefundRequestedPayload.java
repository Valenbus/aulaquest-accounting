package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Payload of PURCHASE_REFUND_REQUESTED as Market sends it (#435), read with the common snake_case
 * mapper. Only shape is read here: what each field must hold is checked by the refund.
 *
 * @param orderId order of the purchase, the order_id of the hold; UUID
 * @param studentId student who paid
 * @param courseId cohort of the account
 * @param holdId hold that was charged; UUID
 * @param amount coins Market charged, read as a node to tell a missing value from a non-number
 * @param reason short audit reason, stored in the reversal entry
 * @param llmOrderStatus optional, opaque state LLM reported when closing the order without delivery
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public record PurchaseRefundRequestedPayload(String orderId, String studentId, String courseId,
                                             String holdId, JsonNode amount, JsonNode reason,
                                             JsonNode llmOrderStatus) {
}
