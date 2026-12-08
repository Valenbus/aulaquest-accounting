package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.listeners.inventory.ItemConfirmedInboundHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditFailureReporter;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * What the inbound handler lets through when the charges are missing: a time-based item reaches
 * the handler that answers Market, and every other missing or unusable ceiling still goes to the
 * DLT as before.
 */
class ItemConfirmedTimeBasedInboundTest {

    private static final String EVENT_ID = "123e4567-e89b-12d3-a456-426614174000";

    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final ItemConfirmedHandler domain = mock(ItemConfirmedHandler.class);
    private final ItemConfirmedInboundHandler handler = new ItemConfirmedInboundHandler(domain, org.mockito.Mockito.mock(ItemCreditFailureReporter.class), mapper);

    @Test
    @DisplayName("a time-based item (no max_charges, with duration_minutes) is read and handed over")
    void aTimeBasedItemIsHandedOver() throws Exception {
        handler.handle(event("null", "60"));

        ArgumentCaptor<ItemConfirmed> sent = ArgumentCaptor.forClass(ItemConfirmed.class);
        verify(domain).handle(eq(EVENT_ID), eq("ITEM_CONFIRMED"), eq("market-service"), sent.capture());
        assertNull(sent.getValue().maxCharges());
        assertTrue(sent.getValue().timeBased());
        assertEquals(Integer.valueOf(60), sent.getValue().validDurationMinutes());
    }

    @Test
    @DisplayName("without max_charges and without a duration it is malformed, as before")
    void withoutChargesAndDurationItIsMalformed() throws Exception {
        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event("null", "null")));

        verify(domain, never()).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a ceiling of zero or less is handed over, so Market is answered with INVALID_ITEM")
    void aCeilingOfZeroOrLessIsHandedOver() throws Exception {
        handler.handle(event("0", "null"));
        handler.handle(event("-1", "null"));
        handler.handle(event("0", "60"));

        verify(domain, times(3)).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a duration that is not a number is handed over too: Market is answered, not the DLT")
    void aDurationThatIsNotANumberIsHandedOver() throws Exception {
        handler.handle(event("null", "\"60\""));
        handler.handle(event("null", "1.5"));

        verify(domain, times(2)).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("an item with charges is handed over as before")
    void anItemWithChargesIsHandedOver() throws Exception {
        handler.handle(event("2", "null"));

        verify(domain).handle(eq(EVENT_ID), eq("ITEM_CONFIRMED"), eq("market-service"), any());
    }

    private InboundEvent event(String maxCharges, String durationMinutes) throws Exception {
        String payload = "{\"student_id\":\"stu-1\",\"course_id\":\"crs-1\","
                + "\"order_id\":\"3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6c\",\"catalog_item_id\":\"42\","
                + "\"item_name\":\"Boost\",\"item_type\":\"BOOST_XP\",\"effect\":\"BOOST_XP\","
                + "\"applicable_challenge_scope\":\"ALL\",\"usable_in_exams\":true,\"max_charges\":" + maxCharges + ",\"duration_minutes\":" + durationMinutes + "}";
        return new InboundEvent("market.events", "stu-1:crs-1", EVENT_ID, "ITEM_CONFIRMED", "market-service",
                "2026-10-15T12:00:00Z", mapper.readTree(payload));
    }
}
