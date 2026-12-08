package ar.edu.utn.frc.tup.p4.dtos.inventory;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Payload of {@code ITEM_CREDIT_FAILED}: Accounting could not credit an item of a Market order.
 * Market finds its order through {@code source_reference_id}, the same field that
 * {@link ItemCreditedPayload} carries.
 *
 * @param studentId external student identifier
 * @param courseCohortId external cohort identifier, written as {@code course_id}
 * @param sourceReferenceId order of Market that could not be credited
 * @param reason {@link ItemCreditFailureReason} name
 * @param message short explanation in English, without internal detail
 */
@SuppressWarnings("PMD.CommentSize")
public record ItemCreditFailedPayload(String studentId, @JsonProperty("course_id") String courseCohortId,
                                      String sourceReferenceId, String reason, String message) {
}
