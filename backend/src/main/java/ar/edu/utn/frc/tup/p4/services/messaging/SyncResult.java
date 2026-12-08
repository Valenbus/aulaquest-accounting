package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor.Outcome;

/**
 * Result of a synchronous command processed by {@link CommandReplyProcessor#processSync}.
 *
 * @param <T> type of domain result
 * @param result domain result on success, null on rejection
 * @param storedReply saved reply from processed_events
 * @param outcome execution outcome (APPLIED, REJECTED, RESENT)
 */
@SuppressWarnings("PMD.CommentSize")
public record SyncResult<T>(T result, StoredCommandReply storedReply, Outcome outcome) {

    /**
     * Applied outcome on first execution.
     * @param <T> result type
     * @param result domain result
     * @param storedReply saved reply
     * @return applied sync result
     */
    public static <T> SyncResult<T> applied(T result, StoredCommandReply storedReply) {
        return new SyncResult<>(result, storedReply, Outcome.APPLIED);
    }

    /**
     * Rejected outcome on first execution.
     * @param <T> result type
     * @param storedReply saved reply
     * @return rejected sync result
     */
    public static <T> SyncResult<T> rejected(StoredCommandReply storedReply) {
        return new SyncResult<>(null, storedReply, Outcome.REJECTED);
    }

    /**
     * Redelivered success on replay.
     * @param <T> result type
     * @param result domain result
     * @param storedReply saved reply
     * @return redelivered success sync result
     */
    public static <T> SyncResult<T> redeliveredSuccess(T result, StoredCommandReply storedReply) {
        return new SyncResult<>(result, storedReply, Outcome.RESENT);
    }

    /**
     * Redelivered rejection on replay.
     * @param <T> result type
     * @param storedReply saved reply
     * @return redelivered rejection sync result
     */
    public static <T> SyncResult<T> redeliveredRejection(StoredCommandReply storedReply) {
        return new SyncResult<>(null, storedReply, Outcome.RESENT);
    }

    /**
     * Conflicting request_id on replay.
     * @param <T> result type
     * @param storedReply saved reply
     * @return conflict sync result
     */
    public static <T> SyncResult<T> conflict(StoredCommandReply storedReply) {
        return new SyncResult<>(null, storedReply, Outcome.CONFLICT);
    }

    /**
     * Indicates whether the stored reply conflicts with the requested command.
     * @return true if conflict
     */
    public boolean isConflict() {
        return outcome == Outcome.CONFLICT;
    }

    /**
     * Indicates whether this result represents a business rejection.
     * @return true if the stored reply is a rejection
     */
    public boolean isRejection() {
        return storedReply != null && storedReply.eventType() != null
                && storedReply.eventType().endsWith("_REJECTED");
    }

    /**
     * Indicates whether this was a replay/redelivery.
     * @return true if the outcome is a redelivery
     */
    public boolean isRedelivery() {
        return outcome != null && outcome.isRedelivery();
    }
}
