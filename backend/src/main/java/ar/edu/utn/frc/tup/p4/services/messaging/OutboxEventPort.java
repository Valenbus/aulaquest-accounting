package ar.edu.utn.frc.tup.p4.services.messaging;

/**
 * Contrato que usa cada dominio para publicar un hecho, desde su propia
 * transaccion. La fila se escribe junto al cambio de negocio, asi que el
 * motor garantiza que sean atomicos. Nada llega al bus desde aca: publicar
 * es tarea exclusiva del relay. La entrega es at-least-once.
 */
public interface OutboxEventPort {

    /** Event type of the one platform-wide catalog publication. */
    String GLOBAL_CATALOG_EVENT_TYPE = "PARAMETER_CATALOG_DECLARED";

    /**
     * Encola un evento para publicacion dentro de la transaccion del llamador.
     * Exige una transaccion ya abierta. Resuelve el topico aca y no al
     * publicar, para que un evento sin ruta falle en la transaccion del dueno.
     * @param message datos del evento de salida
     */
    void append(OutboxMessage message);

    /**
     * Enqueues the platform-wide parameter catalog without an organization.
     * Implementations must reject every other aggregate and event type.
     * @param message catalog snapshot
     */
    void appendGlobal(OutboxMessage message);

    /**
     * Vuelve a encolar una respuesta ya escrita, con su mismo eventId, para
     * un comando que llego repetido. Exige la transaccion del llamador y no
     * toca estado de negocio: el receptor deduplica por eventId.
     * @param message la respuesta guardada, tal como se escribio
     */
    void resend(OutboxMessage message);
}
