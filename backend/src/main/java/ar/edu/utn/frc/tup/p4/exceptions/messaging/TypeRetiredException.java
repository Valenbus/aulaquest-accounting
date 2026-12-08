package ar.edu.utn.frc.tup.p4.exceptions.messaging;

// Un comando de una funcion retirada (el casino de Mercado) que llega tarde no
// se ignora: puede traer monedas que el alumno ya pago. Va al DLT para que se
// compense a mano, y se cuenta como un handler apagado (inbound.disabled).
/**
 * Llego un comando que Accounting atendia pero cuya funcion se retiro. No se
 * reintenta y no hay flag que lo vuelva a habilitar.
 */
public class TypeRetiredException extends HandlerDisabledException {

    /** Codigo del rechazo que ve quien mira el DLT. */
    public static final String REJECTION_CODE = "TYPE_RETIRED";

    /** Version de serializacion. */
    private static final long serialVersionUID = 1L;

    /**
     * Construye el rechazo.
     * @param topic topico del que llego
     * @param type eventType retirado
     */
    public TypeRetiredException(String topic, String type) {
        super(REJECTION_CODE, type, type + " on " + topic
                + " belongs to a retired feature of Accounting: compensate it by hand");
    }
}
