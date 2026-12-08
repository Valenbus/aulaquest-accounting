package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundCommand;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.listeners.coins.PurchaseRefundInboundHandler;
import ar.edu.utn.frc.tup.p4.services.impl.coins.PurchaseRefundProcessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Reading of PURCHASE_REFUND_REQUESTED (#435): a broken identity goes to the DLT, and every other
 * field reaches the refund as it arrived, so a bad value is answered with a rejection.
 */
class PurchaseRefundInboundHandlerTest {

    private static final String ORDER = "7f0c8b1e-3c4a-4d2b-9a51-0b2c3d4e5f60";
    private static final String HOLD = "1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d";

    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final PurchaseRefundProcessor processor = mock(PurchaseRefundProcessor.class);
    private final PurchaseRefundInboundHandler handler = new PurchaseRefundInboundHandler(processor, mapper);

    @Test
    @DisplayName("atiende solo PURCHASE_REFUND_REQUESTED en accounting.events")
    void handlesOnlyItsCommand() {
        assertEquals("accounting.events", handler.topic());
        assertEquals(Set.of("PURCHASE_REFUND_REQUESTED"), handler.eventTypes());
    }

    @Test
    @DisplayName("un comando bien formado llega al procesador con los campos en snake_case")
    void aWellFormedCommandReachesTheProcessor() throws Exception {
        handler.handle(event("market-service", "{\"order_id\":\"" + ORDER + "\",\"hold_id\":\"" + HOLD
                + "\",\"student_id\":\"s-1\",\"course_id\":\"c-1\",\"amount\":30.00,"
                + "\"reason\":\"not delivered\",\"llm_order_status\":\"CLOSED\"}"));

        ArgumentCaptor<PurchaseRefundCommand> sent = ArgumentCaptor.forClass(PurchaseRefundCommand.class);
        verify(processor).process(sent.capture());
        PurchaseRefundCommand command = sent.getValue();
        assertEquals(UUID.fromString(ORDER), command.orderId());
        assertEquals(UUID.fromString(HOLD), command.holdId());
        assertEquals("s-1", command.studentId());
        assertEquals("c-1", command.courseId());
        assertEquals(0, new BigDecimal("30.00").compareTo(command.amount().decimalValue()));
        assertEquals("not delivered", command.reason().asText());
        assertEquals("CLOSED", command.llmOrderStatus().asText());
        assertEquals("market-service", command.producer());
    }

    @Test
    @DisplayName("amount, reason y llm_order_status mal formados no van al DLT: los decide la devolucion")
    void badBusinessFieldsAreLeftToTheRefund() throws Exception {
        handler.handle(event("market-service", "{\"order_id\":\"" + ORDER + "\",\"hold_id\":\"" + HOLD
                + "\",\"student_id\":\"s-1\",\"course_id\":\"c-1\",\"amount\":\"treinta\",\"reason\":5}"));

        ArgumentCaptor<PurchaseRefundCommand> sent = ArgumentCaptor.forClass(PurchaseRefundCommand.class);
        verify(processor).process(sent.capture());
        assertEquals("treinta", sent.getValue().amount().asText());
        assertNull(sent.getValue().llmOrderStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"hold_id\":\"" + HOLD + "\",\"student_id\":\"s-1\",\"course_id\":\"c-1\"}",
        "{\"order_id\":\"no-uuid\",\"hold_id\":\"" + HOLD + "\",\"student_id\":\"s-1\",\"course_id\":\"c-1\"}",
        "{\"order_id\":\"" + ORDER + "\",\"student_id\":\"s-1\",\"course_id\":\"c-1\"}",
        "{\"order_id\":\"" + ORDER + "\",\"hold_id\":\"" + HOLD + "\",\"course_id\":\"c-1\"}",
        "{\"order_id\":\"" + ORDER + "\",\"hold_id\":\"" + HOLD + "\",\"student_id\":\"s-1\",\"course_id\":\" \"}",
        "{\"order_id\":\"" + ORDER + "\",\"hold_id\":\"" + HOLD + "\",\"student_id\":\"s-1\","
                + "\"course_id\":\"0123456789012345678901234567890123456\"}",
        "[]"
    })
    @DisplayName("una identidad rota no tiene a quien contestar: va al DLT")
    void aBrokenIdentityGoesToTheDeadLetterTopic(String payload) throws Exception {
        InboundEvent event = event("market-service", payload);

        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event));
        verify(processor, never()).process(any());
    }

    @Test
    @DisplayName("un producer que no entra en processed_events va al DLT")
    void anOversizedProducerGoesToTheDeadLetterTopic() throws Exception {
        InboundEvent event = event("p".repeat(61), "{\"order_id\":\"" + ORDER + "\",\"hold_id\":\"" + HOLD
                + "\",\"student_id\":\"s-1\",\"course_id\":\"c-1\"}");

        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event));
    }

    @Test
    @DisplayName("un comando que agoto los reintentos se contesta con TECHNICAL_FAILURE")
    void aCommandOutOfRetriesIsAnswered() throws Exception {
        handler.onRetriesExhausted(event("market-service", "{\"order_id\":\"" + ORDER + "\",\"hold_id\":\"" + HOLD
                + "\",\"student_id\":\"s-1\",\"course_id\":\"c-1\",\"amount\":30.00}"),
                new IllegalStateException("database down"));

        ArgumentCaptor<PurchaseRefundCommand> sent = ArgumentCaptor.forClass(PurchaseRefundCommand.class);
        verify(processor).rejectAfterRetries(sent.capture());
        verify(processor, never()).process(any());
        assertEquals(UUID.fromString(HOLD), sent.getValue().holdId());
        assertEquals("market-service", sent.getValue().producer());
    }

    private InboundEvent event(String producer, String payload) throws Exception {
        return new InboundEvent("accounting.events", "s-1:c-1", UUID.randomUUID().toString(),
                "PURCHASE_REFUND_REQUESTED", producer, "2026-11-06T10:00:00Z", mapper.readTree(payload));
    }
}
