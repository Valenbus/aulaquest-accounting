package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import java.util.concurrent.CompletableFuture;

/**
 * Transporte que el relay usa para mandar un evento al bus.
 * La implementacion real es KafkaEventPublisher. Si en algun contexto no hay
 * ninguna, el relay no publica nada y las filas quedan pendientes, que es el
 * estado honesto.
 */
public interface EventPublisher {

    // El relay manda una tanda y espera las confirmaciones juntas. La traza se
    // lee al llamar, no al confirmar. Un fallo antes de mandar lanza
    // EventPublicationException; uno posterior completa el resultado con esa
    // misma excepcion, que dice si es del transporte o de la fila (cualquier
    // otra excepcion, de la fila).
    /**
     * Manda el sobre, con la traza vigente como header, sin esperar el ack.
     * @param topic topico destino ya resuelto
     * @param partitionKey key del mensaje, con la forma studentId:courseId
     * @param envelope sobre estandar con el evento
     * @return se completa cuando el broker confirmo, nunca antes
     */
    CompletableFuture<Void> send(String topic, String partitionKey, EventEnvelope envelope);
}
