package ar.edu.utn.frc.tup.p4.listeners.coins;

import ar.edu.utn.frc.tup.p4.shared.Uuids;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundCommand;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundEventType;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.impl.coins.PurchaseRefundProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.AccountingTopic;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Connects Market's PURCHASE_REFUND_REQUESTED (#435), which arrives by accounting.events, with
 * {@link PurchaseRefundProcessor}.
 *
 * <p>Only the identity is checked here: order_id and hold_id as UUID, student_id and course_id
 * as ids of up to 36 characters, and a producer that fits processed_events. Without them there is
 * nobody to answer, so the command goes to the DLT. Every other field is checked by the refund and
 * answered with a rejection.</p>
 */
@Component
@ConditionalOnProperty(name = {"app.coins.purchase-refund.enabled", "app.coins.writer.enabled"},
        havingValue = "true")
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public class PurchaseRefundInboundHandler implements InboundEventHandler {

    /** The one command of this flow. */
    static final String PURCHASE_REFUND_REQUESTED = PurchaseRefundEventType.PURCHASE_REFUND_REQUESTED.name();

    /** Length of the id columns, which are CHAR(36). */
    private static final int MAX_EXTERNAL_ID_LENGTH = 36;

    /** Length of processed_events.source_service. */
    private static final int MAX_PRODUCER_LENGTH = 60;

    /** Idempotency, refund and reply. */
    private final PurchaseRefundProcessor processor;

    /** Common snake_case mapper of Kafka. */
    private final ObjectMapper mapper;

    /**
     * Wires the collaborators.
     * @param refundProcessor idempotency, refund and reply
     * @param objectMapper common snake_case mapper of Kafka
     */
    public PurchaseRefundInboundHandler(PurchaseRefundProcessor refundProcessor, ObjectMapper objectMapper) {
        this.processor = Objects.requireNonNull(refundProcessor, "processor");
        this.mapper = Objects.requireNonNull(objectMapper, "mapper");
    }

    /** {@inheritDoc} */
    @Override
    public String topic() {
        return AccountingTopic.ACCOUNTING_EVENTS.topicName();
    }

    /** {@inheritDoc} */
    @Override
    public Set<String> eventTypes() {
        return Set.of(PURCHASE_REFUND_REQUESTED);
    }

    /** {@inheritDoc} */
    @Override
    public void handle(InboundEvent event) {
        processor.process(commandOf(event));
    }

    /**
     * {@inheritDoc}
     * <p>Market waits for an answer to close the order, so a technical failure that reaches the
     * DLT is answered too: PURCHASE_REFUND_REJECTED with TECHNICAL_FAILURE, and Market can ask
     * again with another event_id. Only a command with a readable identity gets here: a malformed
     * one goes to the DLT without retries.
     */
    @Override
    public void onRetriesExhausted(InboundEvent event, Exception cause) {
        processor.rejectAfterRetries(commandOf(event));
    }

    private PurchaseRefundCommand commandOf(InboundEvent event) {
        String producer = event.producer();
        if (producer == null || producer.isBlank() || producer.length() > MAX_PRODUCER_LENGTH) {
            throw malformed(event, "missing or oversized producer");
        }
        PurchaseRefundRequestedPayload raw = read(event);
        return new PurchaseRefundCommand(event.eventId(), event.eventType(), producer,
                uuid(event, raw.orderId(), "order_id"), uuid(event, raw.holdId(), "hold_id"),
                externalId(event, raw.studentId(), "student_id"), externalId(event, raw.courseId(), "course_id"),
                raw.amount(), raw.reason(), raw.llmOrderStatus());
    }

    private PurchaseRefundRequestedPayload read(InboundEvent event) {
        if (event.payload() == null || !event.payload().isObject()) {
            throw malformed(event, "payload is not an object");
        }
        try {
            return mapper.treeToValue(event.payload(), PurchaseRefundRequestedPayload.class);
        } catch (JsonProcessingException | IllegalArgumentException unreadable) {
            throw new MalformedInboundEventException(PURCHASE_REFUND_REQUESTED + " " + event.eventId()
                    + ": unreadable payload", unreadable);
        }
    }

    private static UUID uuid(InboundEvent event, String value, String field) {
        if (!Uuids.isUuid(value)) {
            throw malformed(event, field + " is required and has to be a UUID");
        }
        return UUID.fromString(value);
    }

    private static String externalId(InboundEvent event, String value, String field) {
        if (value == null || value.isBlank() || value.length() > MAX_EXTERNAL_ID_LENGTH) {
            throw malformed(event, field + " is required and cannot exceed " + MAX_EXTERNAL_ID_LENGTH
                    + " characters");
        }
        return value;
    }

    private static MalformedInboundEventException malformed(InboundEvent event, String reason) {
        return new MalformedInboundEventException(PURCHASE_REFUND_REQUESTED + " " + event.eventId() + ": " + reason);
    }
}
