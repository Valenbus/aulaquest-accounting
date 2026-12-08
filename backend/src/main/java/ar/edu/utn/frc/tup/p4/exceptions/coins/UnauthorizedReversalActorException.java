package ar.edu.utn.frc.tup.p4.exceptions.coins;

/**
 * The requesting actor is not authorized to reverse a coins ledger entry.
 * Only ADMIN may request a reversal; a role value carried in a request
 * payload does not prove authorization by itself.
 */
public final class UnauthorizedReversalActorException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates an unauthorized-actor error.
     * @param message reason why the actor was rejected
     */
    public UnauthorizedReversalActorException(String message) {
        super(message);
    }

    /**
     * Creates an unauthorized-actor error caused by an unparseable role.
     * @param message reason why the actor was rejected
     * @param cause the underlying parsing failure
     */
    public UnauthorizedReversalActorException(String message, Throwable cause) {
        super(message, cause);
    }
}
