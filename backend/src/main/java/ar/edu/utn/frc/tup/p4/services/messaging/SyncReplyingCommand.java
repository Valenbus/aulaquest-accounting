package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.exceptions.messaging.CommandRejectedException;

/**
 * Contract for a synchronous command processed by
 * {@link CommandReplyProcessor#processSync}.
 *
 * @param <T> type of the domain result
 */
@SuppressWarnings("PMD.CommentSize")
public interface SyncReplyingCommand<T> {

    /**
     * Applies the business change inside the attempt transaction
     * and returns the result along with the outbox message to save.
     * @return synchronous reply
     */
    SyncReply<T> apply();

    /**
     * Builds the rejection outbox message to save inside the rejection transaction.
     * @param rejection business rejection cause
     * @return rejection outbox message
     */
    OutboxMessage rejectionReply(CommandRejectedException rejection);

    /**
     * Reconstructs the domain result from the saved reply on replay.
     * @param reply saved reply from processed_events
     * @return reconstructed domain result
     */
    T deserializeSuccess(StoredCommandReply reply);

    /**
     * Checks whether the stored reply is compatible with this command.
     * @param reply saved reply from processed_events
     * @return true if compatible
     */
    default boolean isCompatibleReply(StoredCommandReply reply) {
        return true;
    }
}
