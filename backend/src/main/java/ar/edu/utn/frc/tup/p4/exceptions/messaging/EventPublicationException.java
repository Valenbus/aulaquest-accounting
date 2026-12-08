package ar.edu.utn.frc.tup.p4.exceptions.messaging;

/**
 * Se lanza cuando el broker no confirmo la publicacion de un evento.
 * El relay la captura, deja la fila pendiente y reintenta en la corrida
 * siguiente con el mismo eventId. Distingue si el fallo es transitorio
 * (broker caido o lento: afecta a todas las filas) o propio de esta fila
 * (mensaje demasiado grande, no serializable: reintentar no lo arregla).
 */
public class EventPublicationException extends RuntimeException {

    /** Version de serializacion. */
    private static final long serialVersionUID = 1L;

    /** true si el fallo es del transporte y no de esta fila en particular. */
    private final boolean transientFailure;

    /**
     * Construye la excepcion nombrando el evento que no se pudo publicar.
     * @param eventId identificador del evento
     * @param cause fallo original del cliente de Kafka
     * @param transportFailure true si el fallo es del transporte y no de la fila
     */
    public EventPublicationException(String eventId, Throwable cause, boolean transportFailure) {
        super("El broker no confirmo la publicacion del evento " + eventId, cause);
        this.transientFailure = transportFailure;
    }

    /**
     * Indica si el fallo es del transporte (vale la pena cortar el lote y
     * esperar) o de la fila (conviene aislarla y seguir con las demas claves).
     * @return true si el fallo es transitorio
     */
    public boolean isTransientFailure() {
        return transientFailure;
    }
}
