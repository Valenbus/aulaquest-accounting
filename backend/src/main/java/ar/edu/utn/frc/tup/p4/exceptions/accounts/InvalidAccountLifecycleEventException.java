package ar.edu.utn.frc.tup.p4.exceptions.accounts;

/** Invalid Courses event shape or identifier. */
public final class InvalidAccountLifecycleEventException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public InvalidAccountLifecycleEventException(String message) {
        super(message);
    }

    public InvalidAccountLifecycleEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
