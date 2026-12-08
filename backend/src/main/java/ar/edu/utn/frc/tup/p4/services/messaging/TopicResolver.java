package ar.edu.utn.frc.tup.p4.services.messaging;

/**
 * Resuelve el topico destino de una fila de outbox antes de publicarla.
 * Recibe el tipo de agregado y el de evento: hoy todo va a un unico topico,
 * pero el tipo de evento queda para nombrar el par que no se pudo rutear.
 */
public interface TopicResolver {

    /**
     * Resuelve el topico al que hay que publicar un evento.
     * @param aggregateType clave de ruteo de la fila de outbox
     * @param eventType tipo del evento que se publica
     * @return el nombre del topico destino
     */
    String resolve(String aggregateType, String eventType);
}
