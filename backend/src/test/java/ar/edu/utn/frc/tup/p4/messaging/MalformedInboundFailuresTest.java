package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.KafkaMessagingConfig;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidAccountLifecycleEventException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.UnprocessableHoldEnvelopeException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.messaging.MalformedInboundFailures;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Un mensaje mal formado va directo al DLT, sin reintentos (CLAUDE.md, "Mensajeria"),
 * tambien cuando lo detecta un listener con su propia excepcion de validacion.
 */
class MalformedInboundFailuresTest {

    @ParameterizedTest
    @ValueSource(classes = {MalformedInboundEventException.class, InvalidAccountLifecycleEventException.class,
            UnprocessableHoldEnvelopeException.class})
    @DisplayName("el manejador de errores del servicio no reintenta ninguna excepcion de mensaje mal formado")
    void theErrorHandlerDoesNotRetryMalformedMessages(Class<? extends Exception> type) {
        DefaultErrorHandler handler = errorHandler();

        assertEquals(Boolean.FALSE, handler.removeClassification(type), type.getSimpleName());
    }

    @Test
    @DisplayName("un fallo tecnico sigue con los reintentos de siempre")
    void aTechnicalFailureIsStillRetried() {
        DefaultErrorHandler handler = errorHandler();

        assertNull(handler.removeClassification(IllegalStateException.class));
    }

    @Test
    @DisplayName("la falla de un listener con su propia validacion se reconoce aunque llegue envuelta")
    void aWrappedListenerValidationFailureIsMalformed() {
        assertTrue(MalformedInboundFailures.isMalformed(new ListenerExecutionFailedException("listener failed",
                new InvalidAccountLifecycleEventException("courses.events payload is not valid JSON"))));
    }

    @Test
    @DisplayName("una falla tecnica no es un mensaje mal formado")
    void aTechnicalFailureIsNotMalformed() {
        assertFalse(MalformedInboundFailures.isMalformed(new ListenerExecutionFailedException("listener failed",
                new IllegalStateException("database down"))));
        assertFalse(MalformedInboundFailures.isMalformed(null));
    }

    @Test
    @DisplayName("cada llamada devuelve una copia: nadie puede cambiar la lista desde afuera")
    void typesReturnsACopy() {
        Class<? extends Exception>[] types = MalformedInboundFailures.types();
        types[0] = IllegalStateException.class;

        assertEquals(MalformedInboundEventException.class, MalformedInboundFailures.types()[0]);
    }

    @SuppressWarnings("unchecked")
    private static DefaultErrorHandler errorHandler() {
        return new KafkaMessagingConfig().kafkaErrorHandler(mock(ProducerFactory.class), new MessagingProperties(),
                new MessagingMetrics(new SimpleMeterRegistry()), new AuditLogger(), mock(ObjectProvider.class));
    }
}
