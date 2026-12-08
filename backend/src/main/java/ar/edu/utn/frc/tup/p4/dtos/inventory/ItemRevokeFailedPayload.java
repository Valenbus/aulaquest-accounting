package ar.edu.utn.frc.tup.p4.dtos.inventory;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Payload of {@code ITEM_REVOKE_FAILED}: the item of the order cannot be taken back.
 * @param correlationId command identifier of the {@code ITEM_REVOKE_REQUESTED} that is answered
 * @param orderId order of Market
 * @param studentId external student identifier
 * @param courseCohortId external cohort identifier, written as {@code course_id}
 * @param reason {@link ItemRevokeFailureReason} name
 * @param message short explanation in English, without internal detail
 */
@SuppressWarnings("PMD.CommentSize")
public record ItemRevokeFailedPayload(String correlationId, String orderId, String studentId,
                                      @JsonProperty("course_id") String courseCohortId, String reason,
                                      String message) {
}
