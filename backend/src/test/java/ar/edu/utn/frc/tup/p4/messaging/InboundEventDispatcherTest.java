package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.HandlerDisabledException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.TypeRetiredException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEnvelopeReader;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Despacho comun con contratos-kafka v3: primero el filtro por eventType,
 * despues la validacion del sobre, y recien ahi el handler.
 */
class InboundEventDispatcherTest {

    private static final String TOPIC = "accounting.events";
    private static final String EVENT_ID = "123e4567-e89b-12d3-a456-426614174000";

    /** Handler de prueba que anota lo que recibe. */
    private static class RecordingHandler implements InboundEventHandler {
        private final String topic;
        private final Set<String> types;
        private final List<InboundEvent> received = new ArrayList<>();
        private final List<Optional<String>> organizations = new ArrayList<>();

        RecordingHandler(String topic, String... types) {
            this.topic = topic;
            this.types = Set.of(types);
        }

        @Override
        public String topic() {
            return topic;
        }

        @Override
        public Set<String> eventTypes() {
            return types;
        }

        @Override
        public void handle(InboundEvent event) {
            received.add(event);
            organizations.add(OrganizationContext.current());
        }
    }

    private final InboundEnvelopeReader reader = new InboundEnvelopeReader(new MappersConfig().objectMapper());
    private final RecordingHandler holds = new RecordingHandler(TOPIC, "HOLD_CREATE_REQUESTED");
    private final InboundEventDispatcher dispatcher = new InboundEventDispatcher(reader, List.of(holds));

    private static String envelope(String eventType, String eventId, String version) {
        return "{\"organization_id\":\"" + TestOrganizations.TEST_ORGANIZATION_ID + "\","
                + "\"event_id\":\"" + eventId + "\",\"event_type\":\"" + eventType + "\",\"event_version\":" + version
                + ",\"timestamp\":\"2026-09-27T20:00:00Z\",\"producer\":\"tema-09-market-service\","
                + "\"payload\":{\"order_id\":\"ord-1\"}}";
    }

    @Test
    @DisplayName("Caso feliz: un eventType atendido llega al handler con el sobre validado")
    void handledEventReachesItsHandler() {
        boolean handled = dispatcher.dispatch(TOPIC, "stu:crs", envelope("HOLD_CREATE_REQUESTED", EVENT_ID, "1"));

        assertTrue(handled, "el listener lo cuenta como handled");
        assertEquals(1, holds.received.size());
        InboundEvent event = holds.received.get(0);
        assertEquals(EVENT_ID, event.eventId());
        assertEquals("tema-09-market-service", event.producer());
        assertEquals("stu:crs", event.key());
        assertEquals("ord-1", event.payload().path("order_id").asText());
    }

    @Test
    @DisplayName("El handler corre dentro de la organizacion del header del mensaje")
    void theHandlerRunsInsideTheOrganizationOfTheMessage() {
        String message = envelope("HOLD_CREATE_REQUESTED", EVENT_ID, "1")
                .replace(TestOrganizations.TEST_ORGANIZATION_ID, TestOrganizations.OTHER);
        dispatcher.dispatch(TOPIC, "k", message, TestOrganizations.OTHER);

        assertEquals(List.of(Optional.of(TestOrganizations.OTHER)), holds.organizations);
        assertEquals(Optional.empty(), OrganizationContext.current());
    }

    @Test
    @DisplayName("Un evento atendido sin organización se rechaza antes del handler")
    void aMessageWithoutOrganizationIsMalformed() {
        String raw = envelope("HOLD_CREATE_REQUESTED", EVENT_ID, "1")
                .replace("\"organization_id\":\"" + TestOrganizations.TEST_ORGANIZATION_ID + "\",", "");

        assertThrows(MalformedInboundEventException.class, () -> dispatcher.dispatch(TOPIC, "k", raw));
        assertTrue(holds.received.isEmpty());
    }

    @Test
    @DisplayName("Una organizacion mal formada o contradictoria va al DLT sin llegar al handler")
    void aMalformedOrContradictoryOrganizationNeverReachesTheHandler() {
        String malformed = envelope("HOLD_CREATE_REQUESTED", EVENT_ID, "1")
                .replace(TestOrganizations.TEST_ORGANIZATION_ID, "invalid");

        assertThrows(MalformedInboundEventException.class, () -> dispatcher.dispatch(TOPIC, "k",
                envelope("HOLD_CREATE_REQUESTED", EVENT_ID, "1"), "invalid-organization"));
        assertThrows(MalformedInboundEventException.class,
                () -> dispatcher.dispatch(TOPIC, "k", malformed));
        assertThrows(MalformedInboundEventException.class,
                () -> dispatcher.dispatch(TOPIC, "k",
                        envelope("HOLD_CREATE_REQUESTED", EVENT_ID, "1"), TestOrganizations.OTHER));
        assertTrue(holds.received.isEmpty());
    }

    @Test
    @DisplayName("Un eventType ajeno se ignora sin error: no va al DLT")
    void foreignEventTypeIsIgnored() {
        boolean handled = dispatcher.dispatch(TOPIC, "k", envelope("SOMETHING_FROM_ANOTHER_TEAM", EVENT_ID, "1"));

        assertFalse(handled, "el listener lo cuenta como ignored");
        assertTrue(holds.received.isEmpty());
    }

    @Test
    @DisplayName("Un evento propio que vuelve por accounting.events se ignora")
    void ownPublishedEventIsIgnored() {
        dispatcher.dispatch(TOPIC, "k", envelope("HOLD_CREATED", EVENT_ID, "1"));

        assertTrue(holds.received.isEmpty(), "Accounting lee su propio topico: sus respuestas no son comandos");
    }

    @Test
    @DisplayName("Un eventType ajeno mal formado tambien se ignora: el filtro va antes que la validacion")
    void foreignEventTypeIsNotValidated() {
        dispatcher.dispatch(TOPIC, "k", envelope("SOMETHING_FROM_ANOTHER_TEAM", "no-uuid", "\"1\""));

        assertTrue(holds.received.isEmpty());
    }

    @Test
    @DisplayName("El mismo eventType en otro topico no le llega al handler")
    void sameEventTypeOnAnotherTopicIsIgnored() {
        dispatcher.dispatch("market.events", "k", envelope("HOLD_CREATE_REQUESTED", EVENT_ID, "1"));

        assertTrue(holds.received.isEmpty());
    }

    @Test
    @DisplayName("Un comando propio sin handler activo no se ignora: se rechaza para el DLT")
    void ownCommandWithItsHandlerOffIsRejected() {
        HandlerDisabledException rejected = assertThrows(HandlerDisabledException.class,
                () -> dispatcher.dispatch(TOPIC, "k", envelope("PURCHASE_REFUND_REQUESTED", EVENT_ID, "1")));

        assertEquals("HANDLER_DISABLED", rejected.getRejection());
        assertEquals("PURCHASE_REFUND_REQUESTED", rejected.getEventType());
        assertTrue(holds.received.isEmpty());
    }

    @Test
    @DisplayName("Un GAME_PAYOUT_CREDIT que llega tarde, ya retirado el casino, va al DLT con TYPE_RETIRED")
    void retiredCasinoPayoutIsRejectedForTheDlt() {
        TypeRetiredException rejected = assertThrows(TypeRetiredException.class,
                () -> dispatcher.dispatch(TOPIC, "k", envelope("GAME_PAYOUT_CREDIT", EVENT_ID, "1")));

        assertEquals("TYPE_RETIRED", rejected.getRejection());
        assertEquals("GAME_PAYOUT_CREDIT", rejected.getEventType());
        assertFalse(dispatcher.dispatch("market.events", "k", envelope("GAME_PAYOUT_CREDIT", EVENT_ID, "1")));
    }

    @Test
    @DisplayName("El rechazo del handler apagado va antes de validar: un sobre roto tampoco se pierde")
    void disabledCommandIsRejectedBeforeValidation() {
        assertThrows(HandlerDisabledException.class,
                () -> dispatcher.dispatch(TOPIC, "k", envelope("COIN_LEDGER_REVERSAL_REQUESTED", "no-uuid", "\"1\"")));
    }

    @Test
    @DisplayName("Un comando propio de otro topico, sin handler, sigue siendo ajeno en este")
    void ownCommandOfAnotherTopicIsStillForeign() {
        assertFalse(dispatcher.dispatch("market.events", "k", envelope("PURCHASE_REFUND_REQUESTED", EVENT_ID, "1")));
    }

    @ParameterizedTest(name = "eventVersion {0} -> DLT")
    @ValueSource(strings = {"\"1\"", "2", "1.0", "0", "null"})
    @DisplayName("eventVersion distinto del entero JSON 1 va al DLT")
    void wrongEventVersionIsMalformed(String version) {
        assertThrows(MalformedInboundEventException.class,
                () -> dispatcher.dispatch(TOPIC, "k", envelope("HOLD_CREATE_REQUESTED", EVENT_ID, version)));
        assertTrue(holds.received.isEmpty());
    }

    @Test
    @DisplayName("Sin eventVersion va al DLT")
    void missingEventVersionIsMalformed() {
        String raw = "{\"event_id\":\"" + EVENT_ID + "\",\"event_type\":\"HOLD_CREATE_REQUESTED\","
                + "\"timestamp\":\"2026-09-27T20:00:00Z\",\"producer\":\"tema-09\",\"payload\":{}}";

        assertThrows(MalformedInboundEventException.class, () -> dispatcher.dispatch(TOPIC, "k", raw));
    }

    @ParameterizedTest(name = "eventId {0} -> DLT")
    @ValueSource(strings = {"no-uuid", "1-1-1-1-1", ""})
    @DisplayName("eventId que no es UUID va al DLT")
    void invalidEventIdIsMalformed(String eventId) {
        assertThrows(MalformedInboundEventException.class,
                () -> dispatcher.dispatch(TOPIC, "k", envelope("HOLD_CREATE_REQUESTED", eventId, "1")));
    }

    @Test
    @DisplayName("Sin payload objeto va al DLT")
    void payloadThatIsNotAnObjectIsMalformed() {
        String raw = "{\"event_id\":\"" + EVENT_ID + "\",\"event_type\":\"HOLD_CREATE_REQUESTED\",\"event_version\":1,"
                + "\"timestamp\":\"2026-09-27T20:00:00Z\",\"producer\":\"tema-09\",\"payload\":\"{}\"}";

        assertThrows(MalformedInboundEventException.class, () -> dispatcher.dispatch(TOPIC, "k", raw));
    }

    @Test
    @DisplayName("Sin producer va al DLT")
    void missingProducerIsMalformed() {
        String raw = "{\"event_id\":\"" + EVENT_ID + "\",\"event_type\":\"HOLD_CREATE_REQUESTED\",\"event_version\":1,"
                + "\"timestamp\":\"2026-09-27T20:00:00Z\",\"payload\":{}}";

        assertThrows(MalformedInboundEventException.class, () -> dispatcher.dispatch(TOPIC, "k", raw));
    }

    @Test
    @DisplayName("Un producer de mas de 60 caracteres va al DLT sin llegar al handler; con 60 se procesa")
    void producerLongerThanItsColumnIsMalformed() {
        String tooLong = envelope("HOLD_CREATE_REQUESTED", EVENT_ID, "1")
                .replace("tema-09-market-service", "p".repeat(InboundEnvelopeReader.MAX_PRODUCER_LENGTH + 1));
        String fits = envelope("HOLD_CREATE_REQUESTED", EVENT_ID, "1")
                .replace("tema-09-market-service", "p".repeat(InboundEnvelopeReader.MAX_PRODUCER_LENGTH));

        assertThrows(MalformedInboundEventException.class, () -> dispatcher.dispatch(TOPIC, "k", tooLong));
        assertTrue(holds.received.isEmpty());
        dispatcher.dispatch(TOPIC, "k", fits);
        assertEquals(1, holds.received.size());
    }

    @ParameterizedTest(name = "mensaje {0} -> DLT")
    @ValueSource(strings = {"no es json", "[1,2]", "{\"event_id\":\"x\"}", " "})
    @DisplayName("JSON invalido o sin eventType va al DLT: no se puede saber de quien es")
    void unreadableMessageIsMalformed(String raw) {
        assertThrows(MalformedInboundEventException.class, () -> dispatcher.dispatch(TOPIC, "k", raw));
    }

    @Test
    @DisplayName("Solo se suscribe a los topicos que tienen algun handler")
    void subscribesOnlyToTopicsWithHandlers() {
        InboundEventDispatcher twoTopics = new InboundEventDispatcher(reader,
                List.of(holds, new RecordingHandler("market.events", "ITEM_CONFIRMED")));

        assertArrayEquals(new String[] {"accounting.events", "market.events"}, twoTopics.subscribedTopics());
    }

    @Test
    @DisplayName("El listener comun no toma challenges.events: tiene su listener propio (#440)")
    void sharedTopicsLeaveChallengesEventsOut() {
        InboundEventDispatcher withChallenges = new InboundEventDispatcher(reader,
                List.of(holds, new RecordingHandler("challenges.events", "CHALLENGE_COMPLETED")));

        assertArrayEquals(new String[] {"accounting.events", "challenges.events"}, withChallenges.subscribedTopics());
        assertArrayEquals(new String[] {"accounting.events"}, withChallenges.sharedTopics());
    }

    @Test
    @DisplayName("Dos handlers para el mismo topico y eventType frenan el arranque")
    void duplicateRegistrationFailsAtStartup() {
        RecordingHandler other = new RecordingHandler(TOPIC, "HOLD_CREATE_REQUESTED");

        assertThrows(IllegalStateException.class, () -> new InboundEventDispatcher(reader, List.of(holds, other)));
    }

    @Test
    @DisplayName("A PARAMETER_CATALOG_DECLARED keyed T08_ACCOUNTING is ignored before its key is read")
    void catalogDeclarationIsIgnored() {
        String raw = "{\"event_id\":\"" + EVENT_ID + "\",\"event_type\":\"PARAMETER_CATALOG_DECLARED\","
                + "\"event_version\":1,\"timestamp\":\"2026-10-27T12:00:00Z\","
                + "\"producer\":\"tema-08-accounting-service\",\"payload\":{\"owner_microservice\":"
                + "\"T08_ACCOUNTING\",\"catalog_version\":1,\"parameters\":[]}}";

        assertFalse(dispatcher.dispatch(TOPIC, "T08_ACCOUNTING", raw));
        assertTrue(holds.received.isEmpty());
    }

    private static ConsumerRecord<String, String> exhausted(String topic, String value, String organization) {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(topic, 0, 3L, "stu:crs", value);
        if (organization != null) {
            record.headers().add(OrganizationContext.KAFKA_HEADER, organization.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    @Test
    @DisplayName("Al agotar los reintentos el handler recibe el evento dentro de su organizacion")
    void anExhaustedMessageReachesItsHandlerInsideItsOrganization() {
        List<InboundEvent> exhausted = new ArrayList<>();
        List<Optional<String>> organizations = new ArrayList<>();
        RecordingHandler answering = new RecordingHandler(TOPIC, "HOLD_CREATE_REQUESTED") {
            @Override
            public void onRetriesExhausted(InboundEvent event, Exception cause) {
                exhausted.add(event);
                organizations.add(OrganizationContext.current());
                throw new IllegalStateException("answer failed");
            }
        };
        InboundEventDispatcher withAnswer = new InboundEventDispatcher(reader, List.of(answering));

        assertThrows(IllegalStateException.class, () -> withAnswer.onRetriesExhausted(
                exhausted(TOPIC, envelope("HOLD_CREATE_REQUESTED", EVENT_ID, "1"), null),
                new IllegalStateException("down")));

        assertEquals(1, exhausted.size());
        assertEquals(Optional.of(TestOrganizations.TEST_ORGANIZATION_ID), organizations.get(0));
        assertTrue(OrganizationContext.current().isEmpty(), "el contexto se cierra aunque falle la respuesta");
        assertTrue(answering.received.isEmpty(), "no se vuelve a procesar el evento");
    }

    @Test
    @DisplayName("Un topico o un tipo sin handler se ignora en silencio al agotar los reintentos")
    void anExhaustedMessageNobodyHandlesIsIgnoredSilently() {
        String other = envelope("SOMETHING_ELSE", EVENT_ID, "1");
        String own = envelope("HOLD_CREATE_REQUESTED", EVENT_ID, "1");
        IllegalStateException cause = new IllegalStateException("down");

        assertDoesNotThrow(() -> dispatcher.onRetriesExhausted(exhausted("courses.events", own, null), cause));
        assertDoesNotThrow(() -> dispatcher.onRetriesExhausted(exhausted(TOPIC, other, null), cause));
        assertDoesNotThrow(() -> dispatcher.onRetriesExhausted(exhausted(TOPIC, null, null), cause));
    }
}
