package ar.edu.utn.frc.tup.p4.listeners.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditFailureReporter;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundTopic;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Conecta las compras de items confirmadas por Mercado (market.events) con
 * ItemConfirmedHandler, que acredita la instancia en el inventario.
 */
@SuppressWarnings("PMD.CommentSize")
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true")
public class ItemConfirmedInboundHandler implements InboundEventHandler {

    /** Compra de item confirmada. */
    static final String ITEM_CONFIRMED = "ITEM_CONFIRMED";

    /** Caso de uso de acreditacion, con su idempotencia. */
    private final ItemConfirmedHandler handler;

    /** Answers Market when the retries ran out. */
    private final ItemCreditFailureReporter reporter;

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
        return Set.of(ITEM_CONFIRMED);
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
     * <p>Market waits for the confirmation of the order, so a technical failure that reaches
     * the DLT is answered with ITEM_CREDIT_FAILED and TECHNICAL_FAILURE, and Market can send
     * it again with another event_id. Without student or course there is nobody to answer.
     */
    @Override
    public void onRetriesExhausted(InboundEvent event, Exception cause) {
        ItemConfirmed confirmed = read(event);
        if (confirmed.studentId() == null || confirmed.studentId().isBlank()
                || confirmed.courseCohortId() == null || confirmed.courseCohortId().isBlank()) {
            return;
        }
        reporter.reportTechnicalFailure(event.eventId(), event.producer(), confirmed);
    }

    private ItemConfirmed read(InboundEvent event) {
        ItemConfirmed confirmed;
        try {
            confirmed = objectMapper.treeToValue(event.payload(), ItemConfirmed.class);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new MalformedInboundEventException(ITEM_CONFIRMED + " " + event.eventId()
                    + ": unreadable payload", e);
        }
        requireReadable(event, confirmed);
        return confirmed;
    }

    /**
     * Mercado decides the charges and the scope, so a payload without a ceiling
     * or with an unknown scope can never be credited: it goes to the DLT, without
     * retries. A missing orderId, or one that is not a UUID, goes there too: Mercado
     * confirmed in tpi-market#209 that it is always the UUID of the order. A time-based item (no
     * ceiling, with duration_minutes) is readable: it is credited with an end date, or
     * Market is answered with INVALID_ITEM downstream when its duration is not valid. So is
     * an item with a ceiling of zero
     * or less: it is readable, and Market is answered with INVALID_ITEM instead of
     * being left waiting for a reply that never comes.
     * @param event envelope, only for the message of the error
     * @param confirmed payload already read
     */
    private static void requireReadable(InboundEvent event, ItemConfirmed confirmed) {
        String orderId = confirmed.orderId();
        if (!isUuid(orderId)) {
            throw new MalformedInboundEventException(ITEM_CONFIRMED + " " + event.eventId()
                    + ": order_id is required and must be a UUID");
        }
        if (!confirmed.timeBased() && confirmed.maxCharges() == null) {
            throw new MalformedInboundEventException(ITEM_CONFIRMED + " " + event.eventId()
                    + ": max_charges is required");
        }
        String scope = confirmed.applicableChallengeScope();
        if (scope != null && Arrays.stream(ApplicableChallengeScope.values())
                .noneMatch(known -> known.name().equals(scope))) {
            throw new MalformedInboundEventException(ITEM_CONFIRMED + " " + event.eventId()
                    + ": unknown applicable_challenge_scope");
        }
    }

    /**
     * Whether the text is a UUID in its canonical form. UUID.fromString alone also
     * reads shortened forms such as 1-1-1-1-1, so the result is compared with the text.
     * @param value text to check, maybe null
     * @return true for a canonical UUID
     */
    private static boolean isUuid(String value) {
        if (value == null) {
            return false;
        }
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
