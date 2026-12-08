package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import java.util.Objects;

/**
 * Business rejection of a synchronous hold operation,
 * mapped to an HTTP error.
 */
public class HoldSyncRejectionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Error code defining the machine code and HTTP status. */
    private final ApiErrorCode errorCode;

    /**
     * Creates the rejection exception.
     *
     * @param code error code representing the rejection
     * @param message human-readable detail
     */
    public HoldSyncRejectionException(ApiErrorCode code, String message) {
        this(code, message, null);
    }

    /**
     * Creates the rejection exception with a root cause.
     *
     * @param code error code representing the rejection
     * @param message human-readable detail
     * @param cause underlying cause
     */
    public HoldSyncRejectionException(ApiErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = Objects.requireNonNull(code, "errorCode");
    }

    /**
     * @return the error code
     */
    public ApiErrorCode getErrorCode() {
        return errorCode;
    }
}
