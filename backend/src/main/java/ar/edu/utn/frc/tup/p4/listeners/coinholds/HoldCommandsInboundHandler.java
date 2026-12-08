package ar.edu.utn.frc.tup.p4.listeners.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCommandType;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.services.messaging.AccountingTopic;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Conecta los comandos de holds de Mercado, que llegan por accounting.events,
 * con HoldEventListener. La idempotencia y la respuesta son de ese listener.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.holds.commands.enabled", havingValue = "true")
public class HoldCommandsInboundHandler implements InboundEventHandler {

    /** Los cinco comandos de Mercado. */
    private static final Set<String> COMMANDS = Arrays.stream(CoinHoldCommandType.values())
            .map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    /** Entrada de los comandos de holds, independiente de Kafka. */
    private final HoldEventListener holdEventListener;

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
        return COMMANDS;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void handle(InboundEvent event) {
        holdEventListener.onCommand(EventEnvelope.builder()
                .eventId(event.eventId())
                .eventType(event.eventType())
                .eventVersion(EventEnvelope.EVENT_VERSION)
                .producer(event.producer())
                .payload(event.payload().toString())
                .build());
    }
}
