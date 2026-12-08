package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

/**
 * The envelope cannot even be registered for idempotency: unknown eventType,
 * or an eventId or producer that processed_events cannot store. Retrying never
 * fixes it, so it belongs in the Dead Letter Topic, not in a HOLD_REJECTED.
 */
public final class UnprocessableHoldEnvelopeException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the error.
     * @param message what is wrong with the envelope
     */
    public UnprocessableHoldEnvelopeException(String message) {
        super(message);
    }
}
