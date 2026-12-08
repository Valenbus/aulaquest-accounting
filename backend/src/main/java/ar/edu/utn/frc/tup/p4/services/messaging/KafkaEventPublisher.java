package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.configs.KafkaMessagingConfig;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.configs.TraceContext;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.EventPublicationException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.AuthenticationException;
import org.apache.kafka.common.errors.AuthorizationException;
import org.apache.kafka.common.errors.RetriableException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

// El sobre sale como texto JSON plano (StringSerializer), como pide
// contratos-kafka: sin JsonSerializer ni headers con clases Java. Los headers
// son traceparent, en texto W3C, cuando hay una traza vigente, y
// organization_id, la organizacion de la cuenta del evento.
/**
 * Transporte real: manda el sobre a Kafka y devuelve la confirmacion del
 * broker sin esperarla. El resultado se completa recien con el ack
 * (acks=all), porque el relay marca published_at recien despues; cuanto
 * esperarlo lo decide el relay (publish-timeout-seconds).
 */
@Component
public class KafkaEventPublisher implements EventPublisher {

    /** Productor de texto plano de KafkaMessagingConfig. */
    private final KafkaTemplate<String, String> kafkaTemplate;

    /** Mapper del sobre: fechas ISO y payload anidado. */
    private final ObjectMapper envelopeMapper;

    /**
     * Arma el publicador con el mapper del sobre derivado del comun.
     * @param stringTemplate productor de texto plano
     * @param objectMapper mapper comun del servicio
     */
    public KafkaEventPublisher(KafkaTemplate<String, String> stringTemplate, ObjectMapper objectMapper) {
        this.kafkaTemplate = stringTemplate;
        this.envelopeMapper = KafkaMessagingConfig.envelopeObjectMapper(objectMapper);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public CompletableFuture<Void> send(String topic, String partitionKey, EventEnvelope envelope) {
        String eventId = envelope.getEventId();
        String json;
        try {
            json = envelopeMapper.writeValueAsString(envelope);
        } catch (JsonProcessingException e) {
            // Reintentar no lo arregla: la fila tiene un contenido que no se puede publicar.
            throw new EventPublicationException(eventId, e, false);
        }
        ProducerRecord<String, String> record = new ProducerRecord<>(topic, partitionKey, json);
        TraceContext.current().ifPresent(traceparent -> record.headers()
                .add(TraceContext.HEADER, traceparent.getBytes(StandardCharsets.UTF_8)));
        // Also a 7th envelope field, set by the relay: Motor reads the envelope
        // and other consumers the header (decision P3, #351).
        OrganizationContext.current().ifPresent(organization -> record.headers()
                .add(OrganizationContext.KAFKA_HEADER, organization.getBytes(StandardCharsets.UTF_8)));
        CompletableFuture<SendResult<String, String>> sent;
        try {
            sent = kafkaTemplate.send(record);
        } catch (RuntimeException e) {
            // Algunos fallos salen sincronicos de send(), sin pasar por el future:
            // un mensaje mas grande que el maximo, o la metadata que no llega a tiempo.
            throw new EventPublicationException(eventId, e, isRetriable(e));
        }
        CompletableFuture<Void> confirmed = new CompletableFuture<>();
        sent.whenComplete((result, failure) -> {
            if (failure == null) {
                confirmed.complete(null);
            } else {
                Throwable cause = failure instanceof CompletionException && failure.getCause() != null
                        ? failure.getCause() : failure;
                confirmed.completeExceptionally(new EventPublicationException(eventId, cause, isRetriable(cause)));
            }
        });
        return confirmed;
    }

    // Un permiso o una credencial que faltan (TopicAuthorizationException,
    // SaslAuthenticationException) no son de la fila: le pasan a todo el topico y
    // se arreglan sin tocarla. Si contaran como de la fila, el relay frenaria
    // una por una todas las claves hasta reiniciar (B16).
    /**
     * Kafka marca con RetriableException lo que se puede resolver solo
     * (broker caido, lider en eleccion, timeout de metadata). Un permiso o una
     * autenticacion que fallan tambien son del transporte. Todo lo demas, como
     * RecordTooLargeException o SerializationException, es de la fila.
     * @param failure excepcion que devolvio el cliente de Kafka
     * @return true si alguna causa de la cadena es reintentable
     */
    private static boolean isRetriable(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof RetriableException || cause instanceof AuthorizationException
                    || cause instanceof AuthenticationException) {
                return true;
            }
        }
        return false;
    }
}
