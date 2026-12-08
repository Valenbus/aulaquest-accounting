package ar.edu.utn.frc.tup.p4.exceptions.inventory;

/**
 * Raised when the caller may not read the requested inventory: no identity,
 * a role without access, or a student asking for another student's account.
 * The message never says what exists, so a denial reveals nothing about it.
 */
public final class InventoryAccessDeniedException extends RuntimeException {

    /** Serialization version. */
    private static final long serialVersionUID = 1L;

    /** Creates the error with a message that reveals nothing about the data. */
    public InventoryAccessDeniedException() {
        super("Access denied");
    }

    /**
     * Creates the same denial from the permission check that refused the caller.
     * @param cause permission denial that refused the caller
     */
    public InventoryAccessDeniedException(Throwable cause) {
        super("Access denied", cause);
    }
}
