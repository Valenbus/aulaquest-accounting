package ar.edu.utn.frc.tup.p4.listeners.lives;

import ar.edu.utn.frc.tup.p4.dtos.lives.LifePurchaseConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.lives.LifePurchaseConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundTopic;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Conecta las compras de vidas confirmadas por Mercado (market.events) con
 * LifePurchaseConfirmedHandler. Un payload incompleto, con un identificador de
 * mas de 36 caracteres o con una cantidad que no es un entero positivo es mal
 * formado: va directo al DLT, sin reintentos.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lives.purchase.enabled", havingValue = "true")
public class LifePurchaseConfirmedInboundHandler implements InboundEventHandler {

    /** Compra de vidas confirmada. */
    static final String LIFE_PURCHASE_CONFIRMED = "LIFE_PURCHASE_CONFIRMED";

    /** Campos del payload que el contrato define como texto. */
    private static final List<String> TEXT_FIELDS = List.of("student_id", "course_id", "order_id");

    /** Campo de la cantidad comprada. */
    private static final String QUANTITY_FIELD = "quantity";

    /** Largo de student_id, course_cohort_id y source_reference_id (CHAR(36)). */
    private static final int MAX_IDENTIFIER_LENGTH = 36;

    /** Mayor cantidad que entra en el int del handler. */
    private static final BigDecimal MAX_QUANTITY = BigDecimal.valueOf(Integer.MAX_VALUE);

    /** Caso de uso de acreditacion, con su idempotencia. */
    private final LifePurchaseConfirmedHandler handler;

    /** Mapper comun, para leer el payload. */
    private final ObjectMapper objectMapper;

    /**
     * {@inheritDoc}
     */
    @Override
    public String topic() {
        return InboundTopic.MARKET_EVENTS.topicName();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Set<String> eventTypes() {
        return Set.of(LIFE_PURCHASE_CONFIRMED);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void handle(InboundEvent event) {
        handler.handle(event.eventId(), event.eventType(), event.producer(), read(event));
    }

    /**
     * {@inheritDoc}
     * <p>Si la compra agoto los reintentos por una falla tecnica se contesta
     * LIFE_PURCHASE_REJECTED con TECHNICAL_FAILURE y Mercado la reenvia con otro
     * event_id. Un mensaje mal formado no llega hasta aca.
     */
    @Override
    public void onRetriesExhausted(InboundEvent event, Exception cause) {
        handler.rejectAfterRetries(event.eventId(), event.eventType(), event.producer(), read(event));
    }

    private LifePurchaseConfirmed read(InboundEvent event) {
        requireJsonTypes(event);
        LifePurchaseConfirmed purchase;
        try {
            purchase = objectMapper.treeToValue(event.payload(), LifePurchaseConfirmed.class);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw malformed(event, "unreadable payload", e);
        }
        if (purchase == null || isBlank(purchase.studentId()) || isBlank(purchase.courseCohortId())
                || isBlank(purchase.orderId())) {
            throw malformed(event, "student_id, course_id and order_id are required", null);
        }
        if (tooLong(purchase.studentId()) || tooLong(purchase.courseCohortId()) || tooLong(purchase.orderId())) {
            throw malformed(event, "student_id, course_id and order_id must have at most " + MAX_IDENTIFIER_LENGTH
                    + " characters", null);
        }
        if (!isPositiveWhole(purchase.quantity())) {
            throw malformed(event, "quantity must be a positive whole number", null);
        }
        return purchase;
    }

    // Tipos del contrato antes de convertir: Jackson aceptaria "2", 2.0 o 1e2
    // como cantidad y un numero como identificador. Un campo ausente lo
    // rechazan los controles de handle.
    private static void requireJsonTypes(InboundEvent event) {
        JsonNode payload = event.payload();
        if (payload == null || !payload.isObject()) {
            throw malformed(event, "payload must be a JSON object", null);
        }
        for (String field : TEXT_FIELDS) {
            JsonNode value = payload.get(field);
            if (value != null && !value.isNull() && !value.isTextual()) {
                throw malformed(event, field + " must be a string", null);
            }
        }
        JsonNode quantity = payload.get(QUANTITY_FIELD);
        if (quantity != null && !quantity.isNull() && !quantity.isIntegralNumber()) {
            throw malformed(event, "quantity must be a JSON integer", null);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean tooLong(String value) {
        return value.length() > MAX_IDENTIFIER_LENGTH;
    }

    private static boolean isPositiveWhole(BigDecimal quantity) {
        return quantity != null && quantity.signum() > 0 && quantity.stripTrailingZeros().scale() <= 0
                && quantity.compareTo(MAX_QUANTITY) <= 0;
    }

    private static MalformedInboundEventException malformed(InboundEvent event, String reason, Exception cause) {
        return new MalformedInboundEventException(LIFE_PURCHASE_CONFIRMED + " " + event.eventId() + ": " + reason,
                cause);
    }
}
