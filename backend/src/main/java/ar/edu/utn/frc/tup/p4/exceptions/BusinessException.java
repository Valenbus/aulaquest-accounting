package ar.edu.utn.frc.tup.p4.exceptions;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;

import java.util.List;

public class BusinessException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final ApiErrorCode errorCode;

    /** Invalid fields of a validation made by hand; empty for any other error. */
    @SuppressWarnings("serial") // List.of is serializable
    private final List<FieldErrorDetail> fieldErrors;

    public BusinessException(ApiErrorCode cause, String message) {
        this(cause, message, List.of());
    }

    /**
     * Error of a validation made by hand, with one entry per invalid field
     * for the errors list of ErrorApi.
     * @param cause cause of the error
     * @param message text for the client, without internal detail
     * @param invalidFields invalid fields, never the value the client sent
     */
    public BusinessException(ApiErrorCode cause, String message, List<FieldErrorDetail> invalidFields) {
        super(message);
        this.errorCode = cause;
        this.fieldErrors = List.copyOf(invalidFields);
    }

    public ApiErrorCode getErrorCode() {
        return errorCode;
    }

    /**
     * Invalid fields of the request, for the errors list of ErrorApi.
     * @return the fields, or empty when the error is not a validation
     */
    public List<FieldErrorDetail> getFieldErrors() {
        return fieldErrors;
    }
}
