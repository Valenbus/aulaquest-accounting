package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.HandlerDisabledException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.listeners.messaging.InboundEventsListener;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEnvelopeReader;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Set;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * El listener comun cuenta cada mensaje por topico y resultado, sin cambiar
 * que se reintenta y que va al DLT.
 */
class InboundEventsListenerMetricsTest {

    private static final String TOPIC = "accounting.events";
    private static final String EVENT_ID = "123e4567-e89b-12d3-a456-426614174000";

    /** Atiende un tipo que procesa bien y otro que siempre falla. */
    private static final class TwoTypesHandler implements InboundEventHandler {
        @Override
        public String topic() {
            return TOPIC;
        }

        @Override
        public Set<String> eventTypes() {
            return Set.of("HOLD_CREATE_REQUESTED", "HOLD_RELEASE_REQUESTED");
        }

        @Override
        public void handle(InboundEvent event) {
            if ("HOLD_RELEASE_REQUESTED".equals(event.eventType())) {
                throw new IllegalStateException("database down");
            }
        }
    }

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final InboundEventsListener listener = new InboundEventsListener(
            new InboundEventDispatcher(new InboundEnvelopeReader(new MappersConfig().objectMapper()),
                    List.of(new TwoTypesHandler())),
            new MessagingMetrics(registry));

    private static ConsumerRecord<String, String> message(String eventType, String version) {
        String value = "{\"organization_id\":\"" + TestOrganizations.TEST_ORGANIZATION_ID + "\","
                + "\"event_id\":\"" + EVENT_ID + "\",\"event_type\":\"" + eventType + "\",\"event_version\":"
                + version + ",\"timestamp\":\"2026-10-03T12:00:00Z\",\"producer\":\"tema-09-market-service\","
                + "\"payload\":{\"order_id\":\"ord-1\"}}";
        return new ConsumerRecord<>(TOPIC, 0, 0L, "stu:crs", value);
    }

    private double count(String result) {
        return registry.counter("accounting.messaging.inbound", "topic", TOPIC, "result", result).count();
    }

    @Test
    @DisplayName("un mensaje que procesa su handler se cuenta como handled")
    void handledMessageIsCounted() {
        listener.onMessage(message("HOLD_CREATE_REQUESTED", "1"));

        assertEquals(1, count("handled"));
    }

    @Test
    @DisplayName("un eventType que nadie atiende se cuenta como ignored")
    void ignoredMessageIsCounted() {
        listener.onMessage(message("SOMETHING_FROM_ANOTHER_TEAM", "1"));

        assertEquals(1, count("ignored"));
        assertEquals(0, count("handled"));
    }

    @Test
    @DisplayName("un mensaje mal formado se cuenta como malformed y la excepcion sigue hacia el DLT")
    void malformedMessageIsCountedAndRethrown() {
        assertThrows(MalformedInboundEventException.class,
                () -> listener.onMessage(message("HOLD_CREATE_REQUESTED", "2")));

        assertEquals(1, count("malformed"));
    }

    @Test
    @DisplayName("un fallo tecnico se cuenta como failed y la excepcion sigue hacia los reintentos")
    void technicalFailureIsCountedAndRethrown() {
        assertThrows(IllegalStateException.class,
                () -> listener.onMessage(message("HOLD_RELEASE_REQUESTED", "1")));

        assertEquals(1, count("failed"));
    }

    @Test
    @DisplayName("un comando propio con el handler apagado se cuenta y sigue hacia el DLT sin reintentos")
    void disabledOwnCommandIsCountedAndRethrown() {
        assertThrows(HandlerDisabledException.class,
                () -> listener.onMessage(message("PURCHASE_REFUND_REQUESTED", "1")));

        assertEquals(1, count("rejected"));
        assertEquals(0, count("ignored"));
        assertEquals(1, registry.counter("accounting.messaging.inbound.disabled",
                "event_type", "PURCHASE_REFUND_REQUESTED").count());
    }
}
