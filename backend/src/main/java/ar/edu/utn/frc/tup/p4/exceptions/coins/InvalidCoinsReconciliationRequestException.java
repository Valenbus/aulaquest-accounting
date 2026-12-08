package ar.edu.utn.frc.tup.p4.exceptions.coins;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;

import java.util.List;

/**
 * Invalid batch size for the coins reconciliation. The global handler answers
 * it as 400 INVALID_QUERY, like the lives reconciliation and the histories.
 */
public final class InvalidCoinsReconciliationRequestException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the error with its reason.
     * @param message why the request was rejected
     */
    public InvalidCoinsReconciliationRequestException(String message) {
        super(ApiErrorCode.INVALID_QUERY, message);
    }

    /**
     * Creates the error with its reason and the invalid parameter.
     * @param message why the request was rejected
     * @param fieldError the invalid parameter, never the value sent
     */
    public InvalidCoinsReconciliationRequestException(String message, FieldErrorDetail fieldError) {
        super(ApiErrorCode.INVALID_QUERY, message, List.of(fieldError));
    }
}
