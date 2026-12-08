package ar.edu.utn.frc.tup.p4.listeners.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.services.messaging.AccountingTopic;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Connects Market's collective charge command with
 * {@link CollectiveChargeListener}, which owns the idempotency and the reply.
 *
 * <p>Separate from the four single-hold commands: a goal is charged as a whole,
 * so this batch is the only way its coins are debited.</p>
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.holds.collective.enabled", havingValue = "true")
public class CollectiveChargeInboundHandler implements InboundEventHandler {

    /** The one command of this flow. */
    public static final String COLLECTIVE_PURCHASE_CONFIRM_REQUESTED = "COLLECTIVE_PURCHASE_CONFIRM_REQUESTED";

    /** Entry of the collective charge, independent of Kafka. */
    private final CollectiveChargeListener collectiveChargeListener;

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
        return Set.of(COLLECTIVE_PURCHASE_CONFIRM_REQUESTED);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void handle(InboundEvent event) {
        collectiveChargeListener.onCommand(envelopeOf(event));
    }

    /**
     * {@inheritDoc}
     * <p>Market waits for an answer to resolve the goal, so a technical failure
     * that reaches the DLT is answered too: COLLECTIVE_PURCHASE_REJECTED with
     * TECHNICAL_FAILURE, and Market can ask again with another event_id.
     */
    @Override
    public void onRetriesExhausted(InboundEvent event, Exception cause) {
        collectiveChargeListener.onRetriesExhausted(envelopeOf(event));
    }

    private static EventEnvelope envelopeOf(InboundEvent event) {
        return EventEnvelope.builder()
                .eventId(event.eventId())
                .eventType(event.eventType())
                .eventVersion(EventEnvelope.EVENT_VERSION)
                .producer(event.producer())
                .payload(event.payload().toString())
                .build();
    }
}
