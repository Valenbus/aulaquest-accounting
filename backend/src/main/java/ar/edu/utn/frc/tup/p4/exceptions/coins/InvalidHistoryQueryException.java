package ar.edu.utn.frc.tup.p4.exceptions.coins;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;

import java.util.List;

/** Invalid history query: bad page, page size or inverted time window. */
public final class InvalidHistoryQueryException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates an invalid-history-query error.
     * @param message reason why the query was rejected
     */
    public InvalidHistoryQueryException(String message) {
        super(ApiErrorCode.INVALID_QUERY, message);
    }

    /**
     * Creates an invalid-history-query error naming the invalid parameter.
     * @param message reason why the query was rejected
     * @param fieldError the invalid parameter, never the value sent
     */
    public InvalidHistoryQueryException(String message, FieldErrorDetail fieldError) {
        super(ApiErrorCode.INVALID_QUERY, message, List.of(fieldError));
    }
}
