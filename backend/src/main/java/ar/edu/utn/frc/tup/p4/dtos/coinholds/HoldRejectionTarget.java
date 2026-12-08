package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import java.util.Objects;

/**
 * Where a HOLD_REJECTED row goes in the outbox. aggregate_id is CHAR(36): it is the orderId
 * of a creation or the holdId of the other commands when they have UUID format, and the
 * command eventId otherwise, so a malformed id never reaches the INSERT.
 * @param holdId holdId published in HOLD_REJECTED, null for a creation or a malformed holdId
 * @param aggregateId outbox aggregate_id, always a 36-character UUID
 * @param partitionKey Kafka key; null means "studentId:courseId of the hold if it exists, else aggregateId"
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public record HoldRejectionTarget(String holdId, String aggregateId, String partitionKey) {

    /** Rejects a missing aggregate identifier. */
    public HoldRejectionTarget {
        Objects.requireNonNull(aggregateId, "aggregateId");
    }

    /**
     * Target for a command whose ids cannot be trusted at all.
     * @param eventId eventId of the command
     * @return target keyed only by the command eventId
     */
    public static HoldRejectionTarget ofEvent(String eventId) {
        return new HoldRejectionTarget(null, eventId, eventId);
    }

    /**
     * Target for a command about a whole order, whose holds belong to several students:
     * there is no studentId to key by, so the key is courseId:orderId, like a collective goal.
     * @param courseId course of the order
     * @param orderId order the command acts on, with UUID format
     * @return target keyed by courseId:orderId
     */
    public static HoldRejectionTarget ofOrder(String courseId, String orderId) {
        return new HoldRejectionTarget(null, orderId, courseId + ":" + orderId);
    }
}
