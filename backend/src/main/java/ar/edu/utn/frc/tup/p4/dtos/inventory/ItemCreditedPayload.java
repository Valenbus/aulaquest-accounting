package ar.edu.utn.frc.tup.p4.dtos.inventory;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

/**
 * JSON payload of the ITEM_CREDITED event, serialized into the outbox.
 * @param studentId external student identifier
 * @param courseCohortId external cohort identifier
 * @param itemInstanceId identifier of the credited instance
 * @param itemName denormalized item name
 * @param itemType denormalized item type
 * @param sourceReferenceId purchase or auction order reference
 */
@SuppressWarnings("PMD.CommentSize")
public record ItemCreditedPayload(String studentId, @JsonProperty("course_id") String courseCohortId,
                                  UUID itemInstanceId, String itemName, String itemType,
                                  String sourceReferenceId) {
}
