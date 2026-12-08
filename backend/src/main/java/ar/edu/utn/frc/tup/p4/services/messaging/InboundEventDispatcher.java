package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.HandlerDisabledException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.TypeRetiredException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.util.TreeSet;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.stereotype.Component;

// Primero el tipo, despues el resto: un eventType ajeno (o uno propio que
// vuelve por accounting.events) se ignora y se confirma, sin validarlo ni DLT.
// Un comando propio con el handler apagado por flag va al DLT (MSG-06).
// Solo un tipo registrado que llega mal formado se rechaza.
/**
 * Despacho comun de los topicos de entrada: un listener por topico y cada
 * eventType a su handler. Arma la tabla al arrancar y falla si dos handlers
 * reclaman el mismo par topico + eventType.
 */
@Component
@Slf4j
@SuppressWarnings("PMD.CommentSize") // file-wide in PMD 7: one @param per argument of dispatch
public class InboundEventDispatcher {

    /** Lector del sobre de contratos-kafka v3. */
    private final InboundEnvelopeReader reader;
    /** Handler de cada eventType, agrupado por topico. */
    private final Map<String, Map<String, InboundEventHandler>> routes = new HashMap<>();

    /**
     * Arma la tabla de ruteo con los handlers activos.
     * @param envelopeReader lector del sobre
     * @param handlers handlers activos: los de un dominio apagado por flag
     *        no existen
     */
    // Un mapa por topico, una sola vez al arrancar: no es un loop caliente.
    @SuppressWarnings("PMD.AvoidInstantiatingObjectsInLoops")
    public InboundEventDispatcher(InboundEnvelopeReader envelopeReader, List<InboundEventHandler> handlers) {
        this.reader = envelopeReader;
        for (InboundEventHandler handler : handlers) {
            Map<String, InboundEventHandler> byType = routes.computeIfAbsent(handler.topic(), t -> new HashMap<>());
            for (String eventType : handler.eventTypes()) {
                InboundEventHandler previous = byType.putIfAbsent(eventType, handler);
                if (previous != null) {
                    throw new IllegalStateException("Two handlers claim " + eventType + " on " + handler.topic()
                            + ": " + previous.getClass().getSimpleName() + " and "
                            + handler.getClass().getSimpleName());
                }
            }
        }
    }

    /**
     * Topicos con al menos un handler. Solo a esos se suscribe el listener:
     * un topico sin handler no se consume, asi sus eventos no se confirman
     * antes de que exista quien los procese.
     * @return los topicos, ordenados
     */
    public String[] subscribedTopics() {
        return new TreeSet<>(routes.keySet()).toArray(String[]::new);
    }

    /**
     * Topicos con handler que atiende el listener comun: todos menos
     * challenges.events, que tiene su listener propio (ChallengeEventsListener)
     * porque cada mensaje puede esperar a Cursos por PAR-12 (#440).
     * @return los topicos, ordenados
     */
    public String[] sharedTopics() {
        String challenges = InboundTopic.CHALLENGES_EVENTS.topicName();
        return Arrays.stream(subscribedTopics()).filter(topic -> !topic.equals(challenges)).toArray(String[]::new);
    }

    /**
     * Topicos del container de accounting.events: los del listener comun menos
     * market.events, que tiene su container propio (MSG-02). Un KafkaListener no
     * admite una lista vacia: sin ninguno devuelve accounting.events, y ese
     * container no arranca (hasCommonTopics).
     * @return los topicos, ordenados, nunca vacio
     */
    public String[] commonTopics() {
        String market = InboundTopic.MARKET_EVENTS.topicName();
        String[] common = Arrays.stream(sharedTopics()).filter(topic -> !topic.equals(market))
                .toArray(String[]::new);
        return common.length == 0 ? new String[] {AccountingTopic.ACCOUNTING_EVENTS.topicName()} : common;
    }

    /**
     * Indica si el container de accounting.events tiene algun topico con handler.
     * @return true si tiene que arrancar
     */
    public boolean hasCommonTopics() {
        String market = InboundTopic.MARKET_EVENTS.topicName();
        return Arrays.stream(sharedTopics()).anyMatch(topic -> !topic.equals(market));
    }

    /**
     * Indica si un topico tiene algun handler activo. Lo usa el listener para
     * no arrancar el container de un topico sin handler: un topico sin quien
     * lo procese no se consume, asi sus eventos no se confirman antes de tiempo.
     * @param topic nombre del topico
     * @return true si al menos un handler lo atiende
     */
    public boolean handles(String topic) {
        return routes.containsKey(topic);
    }

    /**
     * Entrega un mensaje a su handler o lo ignora si nadie lo atiende.
     * @param topic topico del que llego
     * @param key key del mensaje Kafka
     * @param raw valor del mensaje tal como llego
     * @return true si lo proceso un handler, false si se ignoro
     */
    public boolean dispatch(String topic, String key, String raw) {
        return dispatch(topic, key, raw, null);
    }

    /**
     * Entrega un mensaje a su handler dentro de su organizacion, o lo ignora si
     * nadie lo atiende.
     * @param topic topico del que llego
     * @param key key del mensaje Kafka
     * @param raw valor del mensaje tal como llego
     * @param organizationHeader header organization_id del mensaje, o null
     * @return true si lo proceso un handler, false si se ignoro
     * @throws HandlerDisabledException si es un comando propio sin handler activo
     * @throws TypeRetiredException si es un comando de una funcion retirada
     */
    public boolean dispatch(String topic, String key, String raw, String organizationHeader) {
        JsonNode envelope = reader.parse(raw);
        String eventType = reader.eventTypeOf(envelope);
        InboundEventHandler handler = routes.getOrDefault(topic, Map.of()).get(eventType);
        if (handler == null) {
            if (OwnedInboundTypes.retired(topic, eventType)) {
                log.error("CRITICAL: retired command {} on {} (key {}) sent to the DLT: compensate it by hand",
                        eventType, topic, key);
                throw new TypeRetiredException(topic, eventType);
            }
            if (OwnedInboundTypes.owns(topic, eventType)) {
                log.warn("Command {} on {} has no active handler: its flag is off", eventType, topic);
                throw new HandlerDisabledException(topic, eventType);
            }
            log.debug("Ignoring {} on {}: not handled by Accounting", eventType, topic);
            return false;
        }
        InboundEvent event = reader.validate(topic, key, envelope);
        // Antes del handler, y por lo tanto antes de registrar la idempotencia:
        // un mensaje sin organizacion valida no toca ninguna cuenta y va al DLT
        // (base multi-organizacion, B4).
        String organization = organizationOf(envelope, organizationHeader, eventType);
        try (OrganizationContext.Scope ignored = OrganizationContext.open(organization)) {
            handler.handle(event);
        }
        log.info("Handled {} {} from {}", eventType, event.eventId(), topic);
        return true;
    }

    /**
     * Avisa al handler de un mensaje que agoto los reintentos, antes de
     * mandarlo al DLT. Un topico o un tipo sin handler se ignora en silencio. Lo que falle
     * sube: quien llama decide como registrarlo.
     * @param record mensaje que no se pudo procesar
     * @param cause ultima falla tecnica
     */
    public void onRetriesExhausted(ConsumerRecord<?, ?> record, Exception cause) {
        Map<String, InboundEventHandler> byType = routes.get(record.topic());
        if (byType == null || !(record.value() instanceof String raw)) {
            return;
        }
        JsonNode envelope = reader.parse(raw);
        InboundEventHandler handler = byType.get(reader.eventTypeOf(envelope));
        if (handler == null) {
            return;
        }
        String key = record.key() instanceof String text ? text : null;
        InboundEvent event = reader.validate(record.topic(), key, envelope);
        String organization = organizationOf(envelope, organizationHeader(record), event.eventType());
        try (OrganizationContext.Scope ignored = OrganizationContext.open(organization)) {
            handler.onRetriesExhausted(event, cause);
        }
    }

    /**
     * Lee el header organization_id de un mensaje. Un header que no es texto
     * UTF-8 se lee como llega y despues se rechaza por mal formado.
     * @param record mensaje de Kafka
     * @return el valor del header, o null si no vino
     */
    public static String organizationHeader(ConsumerRecord<?, ?> record) {
        Header header = record.headers().lastHeader(OrganizationContext.KAFKA_HEADER);
        return header == null || header.value() == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private static String organizationOf(JsonNode envelope, String header, String eventType) {
        JsonNode field = envelope.path(OrganizationContext.KAFKA_HEADER);
        String envelopeOrganization = null;
        if (!field.isMissingNode() && !field.isNull()) {
            if (!field.isTextual() || !OrganizationContext.isValid(field.asText())) {
                throw invalidOrganization(eventType);
            }
            envelopeOrganization = field.asText();
        }
        if (header != null && !OrganizationContext.isValid(header)) {
            throw invalidOrganization(eventType);
        }
        if (header != null && envelopeOrganization != null && !header.equalsIgnoreCase(envelopeOrganization)) {
            throw invalidOrganization(eventType);
        }
        String organization = header == null ? envelopeOrganization : header;
        if (organization == null) {
            throw invalidOrganization(eventType);
        }
        return organization;
    }

    private static MalformedInboundEventException invalidOrganization(String eventType) {
        return new MalformedInboundEventException(
                eventType + " organization_id is missing, malformed or contradictory");
    }
}
