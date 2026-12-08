package ar.edu.utn.frc.tup.p4.listeners.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemEquipRequestedHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.AccountingTopic;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Conecta los pedidos de equipar y desequipar de Roadmap, que llegan por
 * accounting.events, con ItemEquipRequestedHandler.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true")
public class ItemEquipInboundHandler implements InboundEventHandler {

    /** Pedido de equipar. */
    static final String EQUIP = "ITEM_EQUIP_REQUESTED";

    /** Pedido de desequipar. */
    static final String UNEQUIP = "ITEM_UNEQUIP_REQUESTED";

    /** Caso de uso de equipar y desequipar, con su idempotencia. */
    private final ItemEquipRequestedHandler handler;

    /** Mapper comun, para leer el payload. */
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
        return Set.of(EQUIP, UNEQUIP);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void handle(InboundEvent event) {
        ItemEquipRequested request;
        try {
            request = objectMapper.treeToValue(event.payload(), ItemEquipRequested.class);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new MalformedInboundEventException(event.eventType() + " " + event.eventId()
                    + ": unreadable payload", e);
        }
        handler.handle(event.eventId(), event.eventType(), event.producer(), request,
                EQUIP.equals(event.eventType()));
    }
}
