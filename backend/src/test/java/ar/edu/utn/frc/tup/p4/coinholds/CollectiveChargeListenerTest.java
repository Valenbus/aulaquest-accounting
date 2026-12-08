package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldCommandRejectedException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.UnprocessableHoldEnvelopeException;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.CollectiveChargeListener;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CollectiveChargeProcessor;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Entry of the collective charge: what goes to the Dead Letter Topic and what is answered.
 *
 * <p>The line between the two is whether the command can be registered for idempotency. Without a
 * usable eventId or producer there is no way to deduplicate it and no way to correlate a reply, so
 * it goes to the DLT. With a usable envelope and a broken payload, Market gets
 * COLLECTIVE_PURCHASE_REJECTED/MALFORMED_COMMAND instead of waiting forever.</p>
 */
class CollectiveChargeListenerTest {

    private static final String PRODUCER = "market-service";
    private static final String ORDER = "11111111-1111-1111-1111-111111111111";
    private static final String COHORT = "22222222-2222-2222-2222-222222222222";
    private static final String HOLD = "aaaaaaaa-1111-1111-1111-111111111111";

    private final CollectiveChargeProcessor processor = mock(CollectiveChargeProcessor.class);
    private final CollectiveChargeListener listener =
            new CollectiveChargeListener(processor, new MappersConfig().objectMapper());

    @Test
    @DisplayName("Un comando bien formado llega al procesador con su contexto")
    void aWellFormedCommandReachesTheProcessor() {
        String eventId = UUID.randomUUID().toString();

        listener.onCommand(envelope(eventId, PRODUCER, goodPayload()));

        ArgumentCaptor<CollectiveChargeContext> context =
                ArgumentCaptor.forClass(CollectiveChargeContext.class);
        ArgumentCaptor<CollectiveChargeCommand> command =
                ArgumentCaptor.forClass(CollectiveChargeCommand.class);
        verify(processor).process(context.capture(), command.capture());
        assertEquals(eventId, context.getValue().eventId());
        assertEquals(PRODUCER, context.getValue().producer());
        assertEquals(ORDER, command.getValue().orderId());
    }

    @Test
    @DisplayName("Un payload roto se contesta como rechazo, no va al DLT")
    void aBrokenPayloadIsAnsweredAsARejectionAndNotSentToTheDlt() {
        String eventId = UUID.randomUUID().toString();

        listener.onCommand(envelope(eventId, PRODUCER, "{roto"));

        ArgumentCaptor<HoldCommandRejectedException> rejection =
                ArgumentCaptor.forClass(HoldCommandRejectedException.class);
        // El order_id no se pudo leer, asi que viaja nulo en vez de fingir ser una orden.
        verify(processor).reject(any(), eq(null), eq(null), rejection.capture());
        assertEquals(HoldRejectionReason.MALFORMED_COMMAND, rejection.getValue().getReason());
        verify(processor, never()).process(any(), any());
    }

    @Test
    @DisplayName("Un eventId que no es UUID va al DLT: no se puede registrar ni correlacionar")
    void anEventIdThatIsNotAUuidGoesToTheDlt() {
        assertThrows(UnprocessableHoldEnvelopeException.class,
                () -> listener.onCommand(envelope("not-a-uuid", PRODUCER, goodPayload())));

        verifyNoInteractions(processor);
    }

    @Test
    @DisplayName("Sin producer va al DLT: la fila de idempotencia lo exige")
    void withoutAProducerItGoesToTheDlt() {
        String eventId = UUID.randomUUID().toString();

        assertThrows(UnprocessableHoldEnvelopeException.class,
                () -> listener.onCommand(envelope(eventId, "  ", goodPayload())));
        assertThrows(UnprocessableHoldEnvelopeException.class,
                () -> listener.onCommand(envelope(eventId, null, goodPayload())));

        verifyNoInteractions(processor);
    }

    @Test
    @DisplayName("Un producer mas largo que la columna va al DLT")
    void anOversizedProducerGoesToTheDlt() {
        assertThrows(UnprocessableHoldEnvelopeException.class, () -> listener.onCommand(
                envelope(UUID.randomUUID().toString(), "x".repeat(61), goodPayload())));

        verifyNoInteractions(processor);
    }

    @Test
    @DisplayName("Un sobre ausente va al DLT")
    void aMissingEnvelopeGoesToTheDlt() {
        assertThrows(UnprocessableHoldEnvelopeException.class, () -> listener.onCommand(null));

        verifyNoInteractions(processor);
    }

    @Test
    @DisplayName("Sin reintentos, un comando legible se contesta TECHNICAL_FAILURE con su meta")
    void aReadableCommandOutOfRetriesIsAnsweredWithItsGoal() {
        String eventId = UUID.randomUUID().toString();

        listener.onRetriesExhausted(envelope(eventId, PRODUCER, goodPayload()));

        ArgumentCaptor<CollectiveChargeContext> context =
                ArgumentCaptor.forClass(CollectiveChargeContext.class);
        ArgumentCaptor<HoldCommandRejectedException> rejection =
                ArgumentCaptor.forClass(HoldCommandRejectedException.class);
        verify(processor).reject(context.capture(), eq(ORDER), eq(COHORT), rejection.capture());
        assertEquals(eventId, context.getValue().eventId());
        assertEquals(HoldRejectionReason.TECHNICAL_FAILURE, rejection.getValue().getReason());
        verify(processor, never()).process(any(), any());
    }

    @Test
    @DisplayName("Sin reintentos, un comando ilegible se contesta igual, sin meta")
    void anUnreadableCommandOutOfRetriesIsAnsweredWithoutAGoal() {
        listener.onRetriesExhausted(envelope(UUID.randomUUID().toString(), PRODUCER, "{roto"));

        ArgumentCaptor<HoldCommandRejectedException> rejection =
                ArgumentCaptor.forClass(HoldCommandRejectedException.class);
        verify(processor).reject(any(), eq(null), eq(null), rejection.capture());
        assertEquals(HoldRejectionReason.TECHNICAL_FAILURE, rejection.getValue().getReason());
    }

    private static EventEnvelope envelope(String eventId, String producer, String payload) {
        return EventEnvelope.builder()
                .eventId(eventId)
                .eventType("COLLECTIVE_PURCHASE_CONFIRM_REQUESTED")
                .eventVersion(EventEnvelope.EVENT_VERSION)
                .producer(producer)
                .payload(payload)
                .build();
    }

    private static String goodPayload() {
        return """
                {"order_id":"%s","course_id":"%s","expected_hold_ids":["%s"],
                 "expected_total_amount":10.00,"settlement":"GOAL_REACHED"}"""
                .formatted(ORDER, COHORT, HOLD);
    }
}
