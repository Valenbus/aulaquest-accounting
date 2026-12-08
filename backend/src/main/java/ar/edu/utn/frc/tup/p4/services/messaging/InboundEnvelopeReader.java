package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// El tipo se lee aparte y antes que el resto: en un topico compartido la
// mayoria de los mensajes son de otros equipos y se ignoran sin validarlos.
// Solo a los que Accounting atiende se les exige el sobre completo.
/**
 * Lee el sobre de contratos-kafka v8 (snake_case) de un mensaje entrante.
 * Todo rechazo es MalformedInboundEventException: el mensaje va al DLT.
 */
@Component
@RequiredArgsConstructor
public class InboundEnvelopeReader {

    /** UUID en su forma canonica 8-4-4-4-12. */
    private static final Pattern UUID_FORMAT = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    // processed_events.source_service es VARCHAR(60): uno mas largo haria fallar
    // registerIfAbsent y se reintentaria como falla tecnica. Es un dato mal formado.
    /** Largo maximo del producer: el de la columna que lo guarda. */
    public static final int MAX_PRODUCER_LENGTH = 60;

    /** Mapper comun del servicio. */
    private final ObjectMapper objectMapper;

    /**
     * Parsea el mensaje. Un JSON invalido no deja saber el tipo: se rechaza.
     * @param raw valor del mensaje tal como llego
     * @return el sobre como arbol JSON
     */
    public JsonNode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new MalformedInboundEventException("Empty message");
        }
        JsonNode envelope;
        try {
            envelope = objectMapper.readTree(raw);
        } catch (JsonProcessingException e) {
            throw new MalformedInboundEventException("Message is not valid JSON", e);
        }
        if (envelope == null || !envelope.isObject()) {
            throw new MalformedInboundEventException("Message is not a JSON object");
        }
        return envelope;
    }

    /**
     * Devuelve el event_type del sobre. Sin event_type no se puede filtrar.
     * @param envelope sobre ya parseado
     * @return el event_type, nunca vacio
     */
    public String eventTypeOf(JsonNode envelope) {
        JsonNode type = envelope.path("event_type");
        if (!type.isTextual() || type.asText().isBlank()) {
            throw new MalformedInboundEventException("Missing event_type");
        }
        return type.asText();
    }

    /**
     * Exige el sobre completo a un mensaje que Accounting atiende.
     * @param topic topico del que llego
     * @param key key del mensaje Kafka
     * @param envelope sobre ya parseado
     * @return el evento listo para el handler
     */
    public InboundEvent validate(String topic, String key, JsonNode envelope) {
        String eventType = eventTypeOf(envelope);
        JsonNode eventId = envelope.path("event_id");
        if (!eventId.isTextual() || !UUID_FORMAT.matcher(eventId.asText()).matches()) {
            throw new MalformedInboundEventException(eventType + ": event_id missing or not a UUID");
        }
        // Entero JSON y exactamente 1: ni "1" como texto, ni 1.0, ni otra version.
        JsonNode version = envelope.path("event_version");
        if (!version.isInt() || version.intValue() != EventEnvelope.EVENT_VERSION) {
            throw new MalformedInboundEventException(eventType + " " + eventId.asText()
                    + ": event_version must be the JSON integer " + EventEnvelope.EVENT_VERSION);
        }
        JsonNode producer = envelope.path("producer");
        if (!producer.isTextual() || producer.asText().isBlank()) {
            throw new MalformedInboundEventException(eventType + " " + eventId.asText() + ": missing producer");
        }
        if (producer.asText().length() > MAX_PRODUCER_LENGTH) {
            throw new MalformedInboundEventException(eventType + " " + eventId.asText()
                    + ": producer longer than " + MAX_PRODUCER_LENGTH + " characters");
        }
        JsonNode payload = envelope.path("payload");
        if (!payload.isObject()) {
            throw new MalformedInboundEventException(eventType + " " + eventId.asText()
                    + ": payload must be a JSON object");
        }
        JsonNode timestamp = envelope.path("timestamp");
        return new InboundEvent(topic, key, eventId.asText(), eventType, producer.asText(),
                timestamp.isTextual() ? timestamp.asText() : null, payload);
    }
}
