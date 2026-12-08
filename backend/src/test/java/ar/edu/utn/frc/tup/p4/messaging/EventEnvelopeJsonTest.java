package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import ar.edu.utn.frc.tup.p4.configs.KafkaMessagingConfig;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * El sobre se tiene que poder leer igual que se escribe: lo que publica el
 * relay es lo mismo que va a deserializar el primer listener de D2.
 */
class EventEnvelopeJsonTest {

    private final ObjectMapper mapper =
            KafkaMessagingConfig.envelopeObjectMapper(new MappersConfig().objectMapper());

    @Test
    @DisplayName("Un sobre publicado se vuelve a leer como EventEnvelope, con el payload anidado intacto")
    void publishedEnvelopeReadsBack() throws Exception {
        EventEnvelope original = EventEnvelope.builder()
                .eventId("d81a")
                .eventType("HOLD_CREATED")
                .eventVersion(EventEnvelope.EVENT_VERSION)
                .timestamp(OffsetDateTime.of(2026, 9, 19, 20, 22, 0, 0, ZoneOffset.UTC))
                .producer("tema-08-accounting-service")
                .payload("{\"hold_id\": \"h-9f21\", \"amount\": 1500.00, \"items\": [1, 2]}")
                .build();

        String json = mapper.writeValueAsString(original);
        EventEnvelope read = mapper.readValue(json, EventEnvelope.class);

        assertEquals(original.getEventId(), read.getEventId());
        assertEquals(original.getEventType(), read.getEventType());
        assertEquals(1, read.getEventVersion());
        assertEquals(original.getProducer(), read.getProducer());
        assertEquals(original.getTimestamp().toInstant(), read.getTimestamp().toInstant());
        assertEquals(mapper.readTree(original.getPayload()), mapper.readTree(read.getPayload()),
                "el payload vuelve como el mismo JSON, no como un string escapado ni un error");
    }

    @Test
    @DisplayName("Con organizacion, organization_id va al final del sobre y se vuelve a leer")
    void organizationTravelsAsTheLastEnvelopeField() throws Exception {
        String organization = TestOrganizations.TEST_ORGANIZATION_ID;
        EventEnvelope original = EventEnvelope.builder()
                .eventId("d81a")
                .eventType("LIQUIDATION_APPLIED")
                .eventVersion(EventEnvelope.EVENT_VERSION)
                .timestamp(OffsetDateTime.of(2026, 10, 22, 20, 0, 0, 0, ZoneOffset.UTC))
                .producer("tema-08-accounting-service")
                .payload("{}")
                .organizationId(organization)
                .build();

        String json = mapper.writeValueAsString(original);
        EventEnvelope read = mapper.readValue(json, EventEnvelope.class);

        assertTrue(json.endsWith(",\"organization_id\":\"" + organization + "\"}"),
                "7.o campo, despues de los seis de contratos-kafka (P3, #351): " + json);
        assertEquals(organization, read.getOrganizationId());
    }

    @Test
    @DisplayName("El mapper del sobre es una copia del comun, y los dos mandan fechas ISO")
    void envelopeMapperIsACopyAndBothWriteIsoDates() {
        ObjectMapper shared = new MappersConfig().objectMapper();
        ObjectMapper envelope = KafkaMessagingConfig.envelopeObjectMapper(shared);

        assertNotSame(shared, envelope, "el del sobre es una copia: no toca al comun");
        assertFalse(shared.isEnabled(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS),
                "el comun arma los payloads del outbox: fechas ISO, no epoch");
        assertFalse(envelope.isEnabled(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS),
                "el del sobre manda fechas ISO");
    }

    @Test
    @DisplayName("Un sobre entrante sin eventVersion se lee con version null, no con 1 inventado")
    void missingEventVersionReadsAsNull() throws Exception {
        String json = "{\"event_id\":\"d81a\",\"event_type\":\"HOLD_CREATE_REQUESTED\","
                + "\"timestamp\":\"2026-09-19T20:22:00Z\",\"producer\":\"tema-09-market-service\","
                + "\"payload\":{}}";

        EventEnvelope read = mapper.readValue(json, EventEnvelope.class);

        assertNull(read.getEventVersion(),
                "contratos-kafka v3 descarta el mensaje sin version: no hay que suponerla");
    }
}
