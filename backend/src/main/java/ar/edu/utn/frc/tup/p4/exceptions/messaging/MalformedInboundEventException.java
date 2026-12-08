package ar.edu.utn.frc.tup.p4.exceptions.messaging;

/**
 * Mensaje entrante de un eventType que Accounting atiende pero que no cumple
 * contratos-kafka v3 o su payload. Reintentarlo no lo arregla: va directo al DLT.
 */
public class MalformedInboundEventException extends RuntimeException {

    /** Version de serializacion. */
    private static final long serialVersionUID = 1L;

    /**
     * Construye la excepcion con el motivo del rechazo.
     * @param message que campo fallo y por que
     */
    public MalformedInboundEventException(String message) {
        super(message);
    }

    /**
     * Construye la excepcion con el motivo y la falla de lectura original.
     * @param message que campo fallo y por que
     * @param cause falla original, por ejemplo de parseo JSON
     */
    public MalformedInboundEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
