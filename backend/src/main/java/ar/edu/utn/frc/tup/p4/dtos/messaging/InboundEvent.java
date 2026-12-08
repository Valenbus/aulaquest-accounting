package ar.edu.utn.frc.tup.p4.dtos.messaging;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Mensaje entrante con el sobre ya validado contra contratos-kafka v3.
 * El payload queda como arbol JSON: cada handler lo lee a su propio tipo.
 * @param topic topico del que llego
 * @param key key del mensaje Kafka, puede ser null
 * @param eventId id del evento, UUID valido
 * @param eventType tipo del evento, uno que Accounting atiende en ese topico
 * @param producer servicio emisor
 * @param timestamp timestamp del sobre como llego, sin validar
 * @param payload payload, siempre un objeto JSON
 */
@SuppressWarnings("PMD.CommentSize") // un @param por componente del record
public record InboundEvent(String topic, String key, String eventId, String eventType, String producer,
                           String timestamp, JsonNode payload) {
}
