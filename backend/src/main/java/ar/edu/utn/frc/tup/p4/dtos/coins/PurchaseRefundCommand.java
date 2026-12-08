package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Objects;
import java.util.UUID;

/**
 * A purchase refund whose identity is readable (#435): the envelope data, the order and hold as
 * UUID, and the student and course. The rest stays as it arrived, so the refund can answer a bad
 * value with a business rejection instead of sending the command to the DLT.
 *
 * @param eventId command eventId; also the correlationId of the reply
 * @param eventType event type, registered as is in processed_events
 * @param producer service that published the command
 * @param orderId order of the purchase
 * @param holdId hold that was charged
 * @param studentId student who paid
 * @param courseId cohort of the account
 * @param amount raw amount, may be null or not a number
 * @param reason raw audit reason, may be null or not text
 * @param llmOrderStatus raw LLM state, may be null
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public record PurchaseRefundCommand(String eventId, String eventType, String producer, UUID orderId,
                                    UUID holdId, String studentId, String courseId, JsonNode amount,
                                    JsonNode reason, JsonNode llmOrderStatus) {

    /**
     * Checks the identity, which every reply and the idempotency row need.
     * @param eventId command eventId
     * @param eventType event type of the envelope
     * @param producer service that published the command
     * @param orderId order of the purchase
     * @param holdId hold that was charged
     * @param studentId student who paid
     * @param courseId cohort of the account
     * @param amount raw amount
     * @param reason raw audit reason
     * @param llmOrderStatus raw LLM state
     */
    public PurchaseRefundCommand {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(producer, "producer");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(holdId, "holdId");
        Objects.requireNonNull(studentId, "studentId");
        Objects.requireNonNull(courseId, "courseId");
    }
}
