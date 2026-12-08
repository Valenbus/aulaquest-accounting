package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryEventType;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditFailedPayload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wire contract of ITEM_CREDIT_FAILED and of the time-based fields of ITEM_CONFIRMED, through
 * real JSON. The names are the ones Market reads in its ItemCreditFailedPayloadDto and writes in
 * its ItemConfirmedPayloadDto.
 */
class ItemCreditFailedContractTest {

    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    @Test
    void itemCreditFailedIsWrittenWithTheNamesMarketReads() throws Exception {
        JsonNode json = mapper.readTree(mapper.writeValueAsString(new ItemCreditFailedPayload("stu-1", "crs-1",
                "3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6c", "ACCOUNT_INACTIVE", "The account is inactive")));

        assertEquals("stu-1", json.get("student_id").asText());
        assertEquals("crs-1", json.get("course_id").asText());
        assertEquals("3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6c", json.get("source_reference_id").asText());
        assertEquals("ACCOUNT_INACTIVE", json.get("reason").asText());
        assertEquals("The account is inactive", json.get("message").asText());
        assertEquals(5, json.size());
        assertFalse(json.has("courseCohortId"));
        assertFalse(json.has("studentId"));
    }

    @Test
    void theEventTypeIsTheOneMarketListensTo() {
        assertEquals("ITEM_CREDIT_FAILED", InventoryEventType.ITEM_CREDIT_FAILED.name());
    }

    @Test
    void aTimeBasedItemConfirmedKeepsItsDurationAndHasNoCharges() throws Exception {
        String json = "{\"student_id\":\"stu-1\",\"course_id\":\"crs-1\",\"order_id\":\"ord-7\","
                + "\"catalog_item_id\":\"42\",\"item_name\":\"Boost\",\"item_type\":\"BOOST_XP\","
                + "\"effect\":\"BOOST_XP\",\"applicable_challenge_scope\":\"ALL\",\"usable_in_exams\":true,\"max_charges\":null,\"duration_minutes\":60,"
                + "\"multiplier\":1.5,\"consumption_rule\":null}";

        ItemConfirmed confirmed = mapper.readValue(json, ItemConfirmed.class);

        assertNull(confirmed.maxCharges());
        assertEquals(Integer.valueOf(60), confirmed.validDurationMinutes());
        assertEquals("BOOST_XP", confirmed.itemEffect());
    }

    @Test
    void anItemWithChargesHasNoDuration() throws Exception {
        String json = "{\"student_id\":\"stu-1\",\"course_id\":\"crs-1\",\"order_id\":\"ord-7\","
                + "\"catalog_item_id\":\"42\",\"item_name\":\"Escudo\",\"item_type\":\"SHIELD\","
                + "\"effect\":\"ABSORB_FAILURE\",\"applicable_challenge_scope\":\"ALL\",\"usable_in_exams\":true,\"max_charges\":2}";

        ItemConfirmed confirmed = mapper.readValue(json, ItemConfirmed.class);

        assertEquals(2, confirmed.maxCharges());
        assertFalse(confirmed.durationPresent());
        assertTrue(confirmed.equals(new ItemConfirmed("stu-1", "crs-1", "ord-7", "42", "Escudo", "SHIELD",
                "ABSORB_FAILURE", 2, "ALL", null, null, null, null, null, BooleanNode.TRUE)));
    }
}
