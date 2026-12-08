package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.EventPublicationException;
import ar.edu.utn.frc.tup.p4.services.messaging.KafkaEventPublisher;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.time.OffsetDateTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.NotLeaderOrFollowerException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SerializationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Como clasifica el publicador cada fallo. El relay decide con isTransientFailure
 * si la fila se reintenta en la proxima corrida o se marca como rechazada, asi que
 * equivocarse aca deja una fila reintentando para siempre o pierde un evento que
 * hubiera salido solo. Un fallo antes de mandar lanza; uno que llega con la
 * confirmacion la completa con la misma excepcion. Cuanto esperar el ack lo decide
 * el relay (OutboxRelayFailurePathsTest). KafkaEventPublisherTest cubre el camino
 * feliz contra un broker real.
 */
class KafkaEventPublisherFailureTest {

    private static final String TOPIC = "accounting.events";
    private static final String KEY = "stu-8821:crs-14";
    private static final String EVENT_ID = "evt-publish-1";

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafkaTemplate = mock(KafkaTemplate.class);

    private KafkaEventPublisher publisher() {
        return new KafkaEventPublisher(kafkaTemplate, new MappersConfig().objectMapper());
    }

    private static EventEnvelope envelope() {
        return EventEnvelope.builder()
                .eventId(EVENT_ID)
                .eventType("HOLD_CREATED")
                .eventVersion(EventEnvelope.EVENT_VERSION)
                .timestamp(OffsetDateTime.parse("2026-10-13T12:00:00Z"))
                .producer("tema-08-accounting-service")
                .payload("{\"amount\": 1500.00}")
                .build();
    }

    private CompletableFuture<SendResult<String, String>> brokerAnswer() {
        CompletableFuture<SendResult<String, String>> answer = new CompletableFuture<>();
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(answer);
        return answer;
    }

    /** La falla con la que se completo la confirmacion. */
    private static EventPublicationException failureOf(CompletableFuture<Void> confirmation) {
        CompletionException wrapped = assertThrows(CompletionException.class, confirmation::join);
        return assertInstanceOf(EventPublicationException.class, wrapped.getCause());
    }

    @Test
    @DisplayName("Manda sin esperar: la confirmacion se completa recien con el ack del broker")
    void theConfirmationCompletesOnlyWithTheBrokerAck() {
        CompletableFuture<SendResult<String, String>> answer = brokerAnswer();

        CompletableFuture<Void> confirmation = publisher().send(TOPIC, KEY, envelope());

        assertFalse(confirmation.isDone(), "without the ack the relay must not mark published_at");
        answer.complete(null);
        assertNull(confirmation.join());
    }

    @Test
    @DisplayName("Un sobre que no se puede serializar no se reintenta y ni siquiera llega al broker")
    void unserializableEnvelopeIsNotTransientAndIsNeverSent() throws Exception {
        ObjectMapper common = mock(ObjectMapper.class);
        ObjectMapper envelopeMapper = mock(ObjectMapper.class);
        when(common.copy()).thenReturn(envelopeMapper);
        when(envelopeMapper.disable(any(SerializationFeature.class))).thenReturn(envelopeMapper);
        JsonProcessingException cause = new JsonProcessingException("payload is not valid JSON") { };
        when(envelopeMapper.writeValueAsString(any())).thenThrow(cause);
        KafkaEventPublisher publisher = new KafkaEventPublisher(kafkaTemplate, common);

        EventPublicationException failure = assertThrows(EventPublicationException.class,
                () -> publisher.send(TOPIC, KEY, envelope()));

        assertFalse(failure.isTransientFailure(), "retrying does not fix a row that cannot be serialized");
        assertSame(cause, failure.getCause());
        assertTrue(failure.getMessage().contains(EVENT_ID), "the message names the event that was not published");
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    @DisplayName("Un error del broker que Kafka marca como reintentable es transitorio")
    void retriableBrokerErrorIsTransient() {
        CompletableFuture<SendResult<String, String>> answer = brokerAnswer();
        CompletableFuture<Void> confirmation = publisher().send(TOPIC, KEY, envelope());

        answer.completeExceptionally(new NotLeaderOrFollowerException("leader election"));

        assertTrue(failureOf(confirmation).isTransientFailure());
    }

    @Test
    @DisplayName("Una causa reintentable mas abajo en la cadena tambien cuenta como transitoria")
    void retriableCauseDeepInTheChainIsTransient() {
        CompletableFuture<SendResult<String, String>> answer = brokerAnswer();
        CompletableFuture<Void> confirmation = publisher().send(TOPIC, KEY, envelope());

        answer.completeExceptionally(new ExecutionException(new RuntimeException("send failed",
                new org.apache.kafka.common.errors.TimeoutException("metadata not available"))));

        assertTrue(failureOf(confirmation).isTransientFailure());
    }

    @Test
    @DisplayName("Un permiso o una credencial que faltan son del topico, no de la fila: transitorios")
    void authorizationAndAuthenticationFailuresAreTransient() {
        CompletableFuture<SendResult<String, String>> denied = brokerAnswer();
        CompletableFuture<Void> deniedConfirmation = publisher().send(TOPIC, KEY, envelope());
        denied.completeExceptionally(
                new org.apache.kafka.common.errors.TopicAuthorizationException(java.util.Set.of(TOPIC)));
        assertTrue(failureOf(deniedConfirmation).isTransientFailure(), "an ACL is fixed without touching the row");

        CompletableFuture<SendResult<String, String>> unauthenticated = brokerAnswer();
        CompletableFuture<Void> unauthenticatedConfirmation = publisher().send(TOPIC, KEY, envelope());
        unauthenticated.completeExceptionally(
                new org.apache.kafka.common.errors.SaslAuthenticationException("rotated credentials"));
        assertTrue(failureOf(unauthenticatedConfirmation).isTransientFailure());
    }

    @Test
    @DisplayName("Un error del broker que no es reintentable es de la fila, no transitorio")
    void nonRetriableBrokerErrorIsNotTransient() {
        CompletableFuture<SendResult<String, String>> answer = brokerAnswer();
        CompletableFuture<Void> confirmation = publisher().send(TOPIC, KEY, envelope());
        SerializationException cause = new SerializationException("bad record");

        answer.completeExceptionally(cause);

        EventPublicationException failure = failureOf(confirmation);
        assertFalse(failure.isTransientFailure());
        assertSame(cause, failure.getCause());
    }

    @Test
    @DisplayName("Un fallo sincronico de send(), como un mensaje mas grande que el maximo, no es transitorio")
    void synchronousSendFailureIsNotTransient() {
        RecordTooLargeException cause = new RecordTooLargeException("message is 2 MB");
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenThrow(cause);

        EventPublicationException failure = assertThrows(EventPublicationException.class,
                () -> publisher().send(TOPIC, KEY, envelope()));

        assertFalse(failure.isTransientFailure(), "a record that is too large fails the same way every time");
        assertSame(cause, failure.getCause());
        assertEquals("El broker no confirmo la publicacion del evento " + EVENT_ID, failure.getMessage());
    }

    @Test
    @DisplayName("Un fallo sincronico reintentable de send(), como la metadata que no llega, es transitorio")
    void synchronousRetriableSendFailureIsTransient() {
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenThrow(new org.apache.kafka.common.errors.TimeoutException("metadata not available"));

        EventPublicationException failure = assertThrows(EventPublicationException.class,
                () -> publisher().send(TOPIC, KEY, envelope()));

        assertTrue(failure.isTransientFailure());
    }
}
