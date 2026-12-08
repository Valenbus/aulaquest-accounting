package ar.edu.utn.frc.tup.p4.exceptions.coins;

/** History access denied: no gateway identity, or not the required role. */
public final class HistoryAccessDeniedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a history-access-denied error.
     * @param message reason why access was denied
     */
    public HistoryAccessDeniedException(String message) {
        super(message);
    }
}
