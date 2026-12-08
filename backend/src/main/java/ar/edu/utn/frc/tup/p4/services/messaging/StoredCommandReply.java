package ar.edu.utn.frc.tup.p4.services.messaging;

/**
 * Respuesta a un comando tal como se guarda en processed_events.result_payload.
 * Conserva el eventId con el que se publico, para que un comando repetido
 * reenvie el mismo mensaje y no uno nuevo: el receptor deduplica por eventId.
 * @param eventId eventId de la respuesta publicada
 * @param eventType tipo de la respuesta
 * @param aggregateType clave de ruteo de la fila del outbox
 * @param aggregateId agregado de la fila del outbox
 * @param partitionKey key de Kafka de la fila del outbox
 * @param payload contenido de negocio como JSON crudo
 */
@SuppressWarnings("PMD.CommentSize") // los @param obligatorios pasan de 6 lineas
public record StoredCommandReply(String eventId, String eventType, String aggregateType, String aggregateId,
                                 String partitionKey, String payload) {

    /**
     * Toma la respuesta exactamente como se escribio en el outbox.
     * @param message fila del outbox de la respuesta
     * @return la respuesta lista para guardarse como result_payload
     */
    public static StoredCommandReply of(OutboxMessage message) {
        return new StoredCommandReply(message.getEventId(), message.getEventType(), message.getAggregateType(),
                message.getAggregateId(), message.getPartitionKey(), message.getPayload());
    }

    /**
     * Rearma la fila del outbox de la respuesta guardada, con su eventId original.
     * @return el mensaje a reenviar
     */
    public OutboxMessage toMessage() {
        return OutboxMessage.builder()
                .eventId(eventId)
                .eventType(eventType)
                .aggregateType(aggregateType)
                .aggregateId(aggregateId)
                .partitionKey(partitionKey)
                .payload(payload)
                .build();
    }

    /**
     * Indica si tiene los seis campos: sin alguno no se puede reenviar. No se
     * llama isComplete para que Jackson no lo escriba como un campo mas.
     * @return true si no falta ninguno
     */
    public boolean hasAllFields() {
        return eventId != null && eventType != null && aggregateType != null && aggregateId != null
                && partitionKey != null && payload != null;
    }
}
