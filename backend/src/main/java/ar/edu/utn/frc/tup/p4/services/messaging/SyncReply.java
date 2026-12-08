package ar.edu.utn.frc.tup.p4.services.messaging;

/**
 * Result of a synchronous command attempt: domain result and outbox message
 * for idempotency storage.
 *
 * @param <T> type of the domain result
 * @param result domain outcome
 * @param message outbox message to save for idempotency (not published to outbox)
 */
@SuppressWarnings("PMD.CommentSize")
public record SyncReply<T>(T result, OutboxMessage message) {
}
