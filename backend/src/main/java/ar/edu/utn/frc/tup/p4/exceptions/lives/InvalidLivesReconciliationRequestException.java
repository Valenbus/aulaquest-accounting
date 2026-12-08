package ar.edu.utn.frc.tup.p4.exceptions.lives;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;

import java.util.List;

/**
 * Tamano de lote invalido para la conciliacion de vidas. El manejador global
 * la responde como 400 INVALID_QUERY, igual que los historiales.
 */
public final class InvalidLivesReconciliationRequestException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /**
     * Crea el error con el motivo.
     * @param message motivo del rechazo
     */
    public InvalidLivesReconciliationRequestException(String message) {
        super(ApiErrorCode.INVALID_QUERY, message);
    }

    /**
     * Crea el error con el motivo y el parametro invalido.
     * @param message motivo del rechazo
     * @param fieldError parametro invalido, nunca el valor recibido
     */
    public InvalidLivesReconciliationRequestException(String message, FieldErrorDetail fieldError) {
        super(ApiErrorCode.INVALID_QUERY, message, List.of(fieldError));
    }
}
