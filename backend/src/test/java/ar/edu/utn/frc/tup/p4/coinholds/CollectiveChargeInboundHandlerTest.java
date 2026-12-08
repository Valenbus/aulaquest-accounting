package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.CollectiveChargeInboundHandler;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.CollectiveChargeListener;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** Connection of the dispatcher with the listener of the collective charge. */
class CollectiveChargeInboundHandlerTest {

    private final CollectiveChargeListener listener = mock(CollectiveChargeListener.class);
    private final CollectiveChargeInboundHandler handler = new CollectiveChargeInboundHandler(listener);

    @Test
    @DisplayName("Un comando que agota los reintentos llega al listener para contestarlo")
    void aCommandOutOfRetriesReachesTheListener() throws Exception {
        String eventId = UUID.randomUUID().toString();
        InboundEvent event = new InboundEvent("accounting.events", "key", eventId,
                CollectiveChargeInboundHandler.COLLECTIVE_PURCHASE_CONFIRM_REQUESTED, "market-service",
                "2026-11-06T12:00:00Z", new ObjectMapper().readTree("{\"order_id\":\"goal\"}"));

        handler.onRetriesExhausted(event, new IllegalStateException("database down"));

        ArgumentCaptor<EventEnvelope> envelope = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(listener).onRetriesExhausted(envelope.capture());
        assertEquals(eventId, envelope.getValue().getEventId());
        assertEquals("market-service", envelope.getValue().getProducer());
        assertEquals("{\"order_id\":\"goal\"}", envelope.getValue().getPayload());
    }
}
