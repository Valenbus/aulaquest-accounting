package ar.edu.utn.frc.tup.p4.dtos.inventory;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Payload of {@code ITEM_REVOKED}: the answer to a revocation that was applied, or that had
 * nothing to revoke. Market reads {@code revoked_item_count} equal to zero as "nothing to take
 * back", not as an error.
 * @param correlationId command identifier of the {@code ITEM_REVOKE_REQUESTED} that is answered
 * @param orderId order of Market
 * @param studentId external student identifier
 * @param courseCohortId external cohort identifier, written as {@code course_id}
 * @param revokedItemCount items taken back by this request
 */
@SuppressWarnings("PMD.CommentSize")
public record ItemRevokedPayload(String correlationId, String orderId, String studentId,
                                 @JsonProperty("course_id") String courseCohortId, int revokedItemCount) {
}
