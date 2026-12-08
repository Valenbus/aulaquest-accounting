package ar.edu.utn.frc.tup.p4.exceptions.messaging;

/**
 * Se lanza cuando una fila de outbox no puede mapearse a ningun topico.
 * Significa que un dominio escribio un evento con una clave de ruteo que
 * nadie registro. Adivinar el destino es peor que fallar.
 */
public class UnroutableEventException extends RuntimeException {

    /** Version de serializacion. */
    private static final long serialVersionUID = 1L;

    /**
     * Construye la excepcion nombrando el par que no se pudo rutear.
     * @param aggregateType clave de ruteo de la fila de outbox
     * @param eventType tipo del evento que no se pudo rutear
     */
    public UnroutableEventException(String aggregateType, String eventType) {
        super("No topic registered for aggregateType '" + aggregateType
                + "' and eventType '" + eventType + "'");
    }
}
