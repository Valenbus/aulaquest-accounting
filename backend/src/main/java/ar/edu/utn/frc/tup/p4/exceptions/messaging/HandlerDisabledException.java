package ar.edu.utn.frc.tup.p4.exceptions.messaging;

// Un comando propio cuyo handler esta apagado por flag no es un tipo ajeno:
// ignorarlo lo perderia sin rastro. Va al DLT como rechazo definitivo y se
// reprocesa cuando el flag se prenda (docs/runbooks/dlt-y-reprocesamiento.md).
/**
 * Llego un comando de entrada de Accounting pero su handler no esta activo
 * porque el flag de su dominio esta apagado. No se reintenta.
 */
public class HandlerDisabledException extends RejectedInboundEventException {

    /** Codigo del rechazo que ve quien mira el DLT. */
    public static final String REJECTION_CODE = "HANDLER_DISABLED";

    /** Version de serializacion. */
    private static final long serialVersionUID = 1L;

    /** Tipo del comando, de un catalogo fijo del codigo. */
    private final String eventType;

    /**
     * Construye el rechazo.
     * @param topic topico del que llego
     * @param type eventType propio cuyo handler esta apagado
     */
    public HandlerDisabledException(String topic, String type) {
        this(REJECTION_CODE, type, type + " on " + topic
                + " is a command of Accounting but its handler is disabled by configuration");
    }

    /**
     * Construye un rechazo de un comando propio sin handler, con otro codigo.
     * @param rejectionCode codigo del rechazo
     * @param type eventType propio sin handler
     * @param message que paso, para quien mire el DLT
     */
    protected HandlerDisabledException(String rejectionCode, String type, String message) {
        super(rejectionCode, message, null);
        this.eventType = type;
    }

    /**
     * Tipo del comando que no se pudo atender.
     * @return el eventType, nunca null
     */
    public String getEventType() {
        return eventType;
    }
}
