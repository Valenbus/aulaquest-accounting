package ar.edu.utn.frc.tup.p4.exceptions.inventory;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;

import java.util.List;

/** Raised when an inventory query has an invalid page, size or identifier. */
public final class InvalidInventoryQueryException extends BusinessException {

    /** Serialization version. */
    private static final long serialVersionUID = 1L;

    /**
     * Creates the error.
     * @param message what is wrong with the query
     */
    public InvalidInventoryQueryException(String message) {
        super(ApiErrorCode.INVALID_QUERY, message);
    }

    /**
     * Creates the error naming the invalid parameters.
     * @param message what is wrong with the query
     * @param fieldErrors the invalid parameters, never the values sent
     */
    public InvalidInventoryQueryException(String message, List<FieldErrorDetail> fieldErrors) {
        super(ApiErrorCode.INVALID_QUERY, message, fieldErrors);
    }
}
