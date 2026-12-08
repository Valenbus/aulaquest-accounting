package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Objects;

/**
 * Payload of COLLECTIVE_PURCHASE_REJECTED, the negative reply of a collective charge.
 *
 * <p>Separate from HOLD_REJECTED on purpose. A batch rejection is about a goal and not about
 * one hold: it has no holdId to report, and Market resolves the goal by {@code orderId} plus
 * {@code courseCohortId}, which the hold payload does not carry. Reusing HOLD_REJECTED forced
 * a null holdId and left the goal unidentifiable.</p>
 *
 * <p>Nothing was debited: every contribution stays PENDING and Market may recompute and retry
 * with a new eventId.</p>
 *
 * <p>{@code orderId} and {@code courseCohortId} are null only when the command arrived so
 * malformed that they could not be read. Market acks such a reply without resolving a goal,
 * so the correlationId stays the only usable link.</p>
 *
 * @param correlationId eventId of the command that is being answered
 * @param orderId goal reference of the batch, null when the command could not be read
 * @param courseCohortId cohort of the goal, published as course_id
 * @param reason stable rejection code
 * @param message human readable detail, never a student identifier
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public record CollectivePurchaseRejectedPayload(String correlationId, String orderId,
                                                @JsonProperty("course_id") String courseCohortId,
                                                HoldRejectionReason reason, String message) {

    /**
     * Checks the two fields that are always present.
     * @param correlationId eventId of the command that is being answered
     * @param orderId goal reference of the batch, may be null
     * @param courseCohortId cohort of the goal, may be null
     * @param reason stable rejection code
     * @param message human readable detail
     */
    public CollectivePurchaseRejectedPayload {
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(reason, "reason");
    }
}
