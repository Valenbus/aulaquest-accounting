package ar.edu.utn.frc.tup.p4.exceptions.audit;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import java.util.List;

/**
 * Pagina, tamano o ventana temporal invalidos en la consulta de auditoria. El
 * manejador global la responde como 400 INVALID_QUERY, igual que los
 * historiales de monedas y de vidas.
 */
public final class InvalidAuditTrailQueryException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /**
     * Crea el error con el motivo y el parametro invalido.
     * @param message motivo del rechazo
     * @param fieldError parametro invalido, nunca el valor recibido
     */
    public InvalidAuditTrailQueryException(String message, FieldErrorDetail fieldError) {
        super(ApiErrorCode.INVALID_QUERY, message, List.of(fieldError));
    }
}
