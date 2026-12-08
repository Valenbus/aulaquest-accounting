package ar.edu.utn.frc.tup.p4.dtos.inventory;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Payload of an {@code ITEM_REVOKE_REQUESTED} command from Market: the purchase of an item
 * was not completed and the item must be taken back from the student.
 * A field Accounting does not know is ignored.
 * @param correlationId command identifier Market correlates the answer with; empty when
 *                      Market does not send one, and then the eventId of the envelope is used
 * @param orderId order of Market whose item is revoked
 * @param studentId external student identifier
 * @param courseCohortId external cohort identifier, written as {@code course_id}
 * @param revokeReason why Market asks for the revocation, for example PURCHASE_NOT_COMPLETED
 */
@SuppressWarnings("PMD.CommentSize")
@JsonIgnoreProperties(ignoreUnknown = true)
public record ItemRevokeRequested(String correlationId, String orderId, String studentId,
                                  @JsonProperty("course_id") String courseCohortId, String revokeReason) {
}
