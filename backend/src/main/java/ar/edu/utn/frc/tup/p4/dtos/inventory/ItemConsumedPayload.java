package ar.edu.utn.frc.tup.p4.dtos.inventory;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

/**
 * JSON payload of the ITEM_CONSUMED event, serialized into the outbox.
 * @param studentId external student identifier
 * @param courseCohortId external cohort identifier
 * @param itemInstanceId identifier of the consumed instance
 * @param itemName denormalized item name
 * @param itemType denormalized item type
 * @param challengeId challenge where the last charge was spent or the item ended;
 *                    null if it ended without one (the expiry job, #447)
 * @param reason why it was consumed: charges exhausted or time expired
 */
@SuppressWarnings("PMD.CommentSize")
public record ItemConsumedPayload(String studentId, @JsonProperty("course_id") String courseCohortId,
                                  UUID itemInstanceId, String itemName, String itemType,
                                  String challengeId, ItemConsumedReason reason) {
}
