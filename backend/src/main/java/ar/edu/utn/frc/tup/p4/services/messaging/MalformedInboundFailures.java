package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidAccountLifecycleEventException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.UnprocessableHoldEnvelopeException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import java.util.List;

// Cada listener con dueno unico (Cursos, Backoffice) y los comandos de holds
// tienen su propia excepcion de validacion; el despacho comun usa
// MalformedInboundEventException. Una excepcion nueva de ese tipo se suma aca.
/**
 * Excepciones de mensaje mal formado (JSON invalido, eventId no UUID, version
 * desconocida). Reintentar no cambia nada: van directo al DLT (CLAUDE.md) y se
 * cuentan como malformed. Una sola lista para el manejador y el recuperador.
 */
public final class MalformedInboundFailures {

    /** Las del despacho comun y las de cada listener. */
    private static final List<Class<? extends Exception>> MALFORMED_TYPES = List.of(
            MalformedInboundEventException.class,
            InvalidAccountLifecycleEventException.class,
            UnprocessableHoldEnvelopeException.class);

    private MalformedInboundFailures() {
    }

    /**
     * Tipos que el manejador de errores no reintenta.
     * @return las excepciones de mensaje mal formado, en un arreglo nuevo
     */
    @SuppressWarnings("unchecked")
    public static Class<? extends Exception>[] types() {
        return MALFORMED_TYPES.toArray(new Class[0]);
    }

    /**
     * Dice si la falla, o alguna de sus causas, es un mensaje mal formado.
     * El listener la entrega envuelta en ListenerExecutionFailedException.
     * @param failure la excepcion que llego al recuperador
     * @return true si es un mensaje mal formado
     */
    public static boolean isMalformed(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            Throwable current = cause;
            if (MALFORMED_TYPES.stream().anyMatch(type -> type.isInstance(current))) {
                return true;
            }
        }
        return false;
    }
}
