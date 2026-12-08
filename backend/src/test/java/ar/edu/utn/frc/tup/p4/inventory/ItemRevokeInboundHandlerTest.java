package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeRequested;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.listeners.inventory.ItemRevokeInboundHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemRevokeRequestedHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** What the revocation listener hands over and what it sends to the DLT. */
class ItemRevokeInboundHandlerTest {

    private static final String EVENT_ID = "22222222-2222-4222-8222-222222222222";
    private static final String ORDER = "3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6c";

    private final ItemRevokeRequestedHandler domain = mock(ItemRevokeRequestedHandler.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final ItemRevokeInboundHandler handler = new ItemRevokeInboundHandler(domain, mapper);

    @Test
    @DisplayName("it attends ITEM_REVOKE_REQUESTED on accounting.events and nothing else")
    void itAttendsTheRevokeCommandOnly() {
        assertEquals("accounting.events", handler.topic());
        assertEquals(java.util.Set.of("ITEM_REVOKE_REQUESTED"), handler.eventTypes());
    }

    @Test
    @DisplayName("a well formed command is read in snake_case and handed over")
    void aCommandIsHandedOver() throws Exception {
        handler.handle(event("{\"correlation_id\":\"" + EVENT_ID + "\",\"order_id\":\"" + ORDER + "\","
                + "\"student_id\":\"stu-1\",\"course_id\":\"crs-1\",\"revoke_reason\":\"PURCHASE_NOT_COMPLETED\","
                + "\"extra\":\"ignored\"}"));

        verify(domain).handle(EVENT_ID, "ITEM_REVOKE_REQUESTED", "market-service",
                new ItemRevokeRequested(EVENT_ID, ORDER, "stu-1", "crs-1", "PURCHASE_NOT_COMPLETED"));
    }

    @Test
    @DisplayName("a revoke_reason Market has not used before is accepted and handed over")
    void anyReasonIsAccepted() throws Exception {
        handler.handle(event("{\"order_id\":\"" + ORDER + "\",\"student_id\":\"stu-1\","
                + "\"course_id\":\"crs-1\",\"revoke_reason\":\"CHARGEBACK\"}"));

        verify(domain).handle(EVENT_ID, "ITEM_REVOKE_REQUESTED", "market-service",
                new ItemRevokeRequested(null, ORDER, "stu-1", "crs-1", "CHARGEBACK"));
    }

    @Test
    @DisplayName("a command without order, student, course or reason is malformed and goes to the DLT")
    void aCommandWithoutIdentityIsMalformed() throws Exception {
        for (String payload : new String[] {
            "{\"student_id\":\"stu-1\",\"course_id\":\"crs-1\",\"revoke_reason\":\"X\"}",
            "{\"order_id\":\"" + ORDER + "\",\"course_id\":\"crs-1\",\"revoke_reason\":\"X\"}",
            "{\"order_id\":\"" + ORDER + "\",\"student_id\":\"stu-1\",\"revoke_reason\":\"X\"}",
            "{\"order_id\":\"" + ORDER + "\",\"student_id\":\"stu-1\",\"course_id\":\"crs-1\"}",
            "{\"order_id\":\"" + ORDER + "\",\"student_id\":\"stu-1\",\"course_id\":\"crs-1\","
                    + "\"revoke_reason\":\" \"}",
            "{\"order_id\":\"" + "o".repeat(37) + "\",\"student_id\":\"stu-1\",\"course_id\":\"crs-1\","
                    + "\"revoke_reason\":\"X\"}"}) {
            InboundEvent event = event(payload);
            assertThrows(MalformedInboundEventException.class, () -> handler.handle(event));
        }

        verify(domain, never()).handle(any(), any(), any(), any());
    }

    private InboundEvent event(String payload) throws Exception {
        return new InboundEvent("accounting.events", "stu-1:crs-1", EVENT_ID, "ITEM_REVOKE_REQUESTED",
                "market-service", "2026-10-15T12:00:00Z", mapper.readTree(payload));
    }
}
