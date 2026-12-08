package ar.edu.utn.frc.tup.p4.listeners.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeRequested;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemRevokeRequestedHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.AccountingTopic;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Connects the {@code ITEM_REVOKE_REQUESTED} commands of Market, which arrive on
 * accounting.events, with {@link ItemRevokeRequestedHandler}. Without student, course or
 * order there is nobody to answer: the command is malformed and goes to the DLT.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true")
@SuppressWarnings("PMD.CommentSize")
public class ItemRevokeInboundHandler implements InboundEventHandler {

    /** Command of Market that asks to take an item back. */
    static final String REVOKE = "ITEM_REVOKE_REQUESTED";
    /** The identifiers are stored as CHAR(36). */
    private static final int MAX_IDENTIFIER_LENGTH = 36;

    /** Idempotent handler of the command. */
    private final ItemRevokeRequestedHandler handler;
    /** Common mapper, to read the payload. */
    private final ObjectMapper objectMapper;

    /**
     * {@inheritDoc}
     */
    @Override
    public String topic() {
        return AccountingTopic.ACCOUNTING_EVENTS.topicName();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Set<String> eventTypes() {
        return Set.of(REVOKE);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void handle(InboundEvent event) {
        ItemRevokeRequested request;
        try {
            request = objectMapper.treeToValue(event.payload(), ItemRevokeRequested.class);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new MalformedInboundEventException(REVOKE + " " + event.eventId() + ": unreadable payload", e);
        }
        require(event, "order_id", request.orderId());
        require(event, "student_id", request.studentId());
        require(event, "course_id", request.courseCohortId());
        if (request.revokeReason() == null || request.revokeReason().isBlank()) {
            throw new MalformedInboundEventException(REVOKE + " " + event.eventId()
                    + ": revoke_reason is required");
        }
        handler.handle(event.eventId(), event.eventType(), event.producer(), request);
    }

    private static void require(InboundEvent event, String field, String value) {
        if (value == null || value.isBlank() || value.length() > MAX_IDENTIFIER_LENGTH) {
            throw new MalformedInboundEventException(REVOKE + " " + event.eventId() + ": " + field
                    + " is required and must have at most " + MAX_IDENTIFIER_LENGTH + " characters");
        }
    }
}
