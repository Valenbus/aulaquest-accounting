package ar.edu.utn.frc.tup.p4.exceptions.messaging;

import java.util.Objects;
import java.util.Optional;

// No es un mensaje mal formado: el sobre y el payload estan bien, y es el
// estado de Accounting el que no lo admite. Tampoco es CommandRejectedException,
// que se contesta con una respuesta de rechazo: un evento no tiene a quien
// contestarle, asi que queda en el DLT para que alguien lo mire.
/**
 * Un evento entrante bien formado que Accounting rechaza de forma definitiva:
 * reintentarlo nunca cambia el resultado. Va al DLT al primer intento y se
 * cuenta como rechazo (DeadLetterReason.REJECTED), no como RETRIES_EXHAUSTED.
 */
public class RejectedInboundEventException extends RuntimeException {

    /** Version de serializacion. */
    private static final long serialVersionUID = 1L;

    /** Codigo del rechazo en SCREAMING_SNAKE_CASE, de un conjunto fijo del codigo. */
    private final String rejection;

    /**
     * Construye el rechazo.
     * @param rejectionCode codigo del rechazo, por ejemplo COHORT_ARCHIVED
     * @param message que paso, en palabras simples, para quien mire el DLT
     * @param cause excepcion de dominio que lo provoco
     */
    public RejectedInboundEventException(String rejectionCode, String message, Throwable cause) {
        super(message, cause);
        this.rejection = Objects.requireNonNull(rejectionCode, "rejectionCode");
    }

    /**
     * Codigo del rechazo.
     * @return el codigo, nunca null
     */
    public String getRejection() {
        return rejection;
    }

    /**
     * Busca un rechazo definitivo en la falla o en sus causas: el listener la
     * entrega envuelta en ListenerExecutionFailedException.
     * @param failure la excepcion que llego al manejador de errores
     * @return el rechazo, o vacio si la falla no es uno
     */
    public static Optional<RejectedInboundEventException> findIn(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof RejectedInboundEventException rejected) {
                return Optional.of(rejected);
            }
        }
        return Optional.empty();
    }
}
