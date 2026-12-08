package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.entity.inventory.ConsumptionRule;
import ar.edu.utn.frc.tup.p4.listeners.inventory.ItemConfirmedInboundHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditFailureReporter;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * consumption_rule as Mercado puts it on the wire (tpi-accounting#148): flat, in snake_case,
 * next to max_charges, with the field order of its ItemConfirmedPayloadDto (tpi-market
 * develop 3238e67d). The value is handed over raw, like the icon: whether it is known is
 * decided downstream, where anything that is not a rule name, text or not, is answered with
 * INVALID_ITEM. Nothing here goes to the DLT.
 */
class ItemConfirmedConsumptionRuleInboundTest {

    private static final String EVENT_ID = "123e4567-e89b-12d3-a456-426614174000";

    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    @Test
    @DisplayName("the consumption_rule of a PER_EXAM boost is read from the payload")
    void theRuleOfABoostIsRead() throws Exception {
        assertEquals(ConsumptionRule.CONSUME_ON_PASS_ONLY,
                handedOver("\"CONSUME_ON_PASS_ONLY\"").knownConsumptionRule());
        assertEquals(ConsumptionRule.ALWAYS_CONSUME, handedOver("\"ALWAYS_CONSUME\"").knownConsumptionRule());
    }

    @Test
    @DisplayName("a shield carries consumption_rule in null, and an absent one reads as null too")
    void aNullOrAbsentRuleIsNull() throws Exception {
        assertTrue(handedOver("null").consumptionRuleKnown());
        assertNull(handedOver("null").knownConsumptionRule());
        assertNull(handedOver(null).consumptionRule());
        assertNull(handedOver(null).knownConsumptionRule());
    }

    @Test
    @DisplayName("an unknown rule, text or not, is handed over and reads as unknown, never as malformed")
    void anUnknownRuleIsHandedOverAndReadsAsUnknown() throws Exception {
        for (String rule : List.of("\"CONSUME_ON_FRIDAYS\"", "\"\"", "\" ALWAYS_CONSUME\"", "{\"a\":1}",
                "[\"ALWAYS_CONSUME\"]", "1", "true")) {
            assertFalse(handedOver(rule).consumptionRuleKnown(), rule);
        }
    }

    private ItemConfirmed handedOver(String rule) throws Exception {
        String ruleField = rule == null ? "" : ",\"consumption_rule\":" + rule;
        String payload = "{\"student_id\":\"stu-1\",\"course_id\":\"crs-1\","
                + "\"order_id\":\"3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6c\",\"catalog_item_id\":\"42\","
                + "\"item_name\":\"Boost x2\",\"item_type\":\"BOOST_COINS\",\"effect\":\"BOOST_COINS\","
                + "\"usable_in_exams\":true,\"max_charges\":3,\"applicable_challenge_scope\":\"ALL\",\"multiplier\":2.00,"
                + "\"duration_minutes\":null" + ruleField + "}";
        ItemConfirmedHandler fresh = mock(ItemConfirmedHandler.class);
        new ItemConfirmedInboundHandler(fresh, org.mockito.Mockito.mock(ItemCreditFailureReporter.class), mapper).handle(new InboundEvent("market.events", "stu-1:crs-1",
                EVENT_ID, "ITEM_CONFIRMED", "market-service", "2026-11-01T12:00:00Z", mapper.readTree(payload)));
        ArgumentCaptor<ItemConfirmed> sent = ArgumentCaptor.forClass(ItemConfirmed.class);
        verify(fresh).handle(eq(EVENT_ID), eq("ITEM_CONFIRMED"), eq("market-service"), sent.capture());
        return sent.getValue();
    }
}
