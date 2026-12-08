package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConsumedPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConsumedReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditedPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipResultPayload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Wire contract of the inventory messages: docs/accounting-modelo.md names the
 * course key "course_id" in every one of them. The Java component keeps the name
 * courseCohortId, so the JSON key must be pinned explicitly. These tests go
 * through real JSON, unlike the ones that build the DTOs in Java.
 */
class InventoryMessagingJsonContractTest {

    private static final UUID ITEM_1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ITEM_2 = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    @Test
    void itemConfirmedReadsCourseIdFromTheMarketPayload() throws Exception {
        String json = "{\"student_id\":\"stu-8821\",\"course_id\":\"crs-14\",\"order_id\":\"ord-2305\","
                + "\"catalog_item_id\":\"cat-item-42\",\"item_name\":\"Escudo\",\"item_type\":\"SHIELD\","
                + "\"effect\":\"ABSORB_FAILURE\"}";

        ItemConfirmed confirmed = mapper.readValue(json, ItemConfirmed.class);

        assertEquals("stu-8821", confirmed.studentId());
        assertEquals("crs-14", confirmed.courseCohortId());
        assertEquals("ord-2305", confirmed.orderId());
        assertEquals("ABSORB_FAILURE", confirmed.itemEffect());
    }

    @Test
    void itemEquipRequestedReadsCourseIdFromTheRoadmapPayload() throws Exception {
        String json = "{\"student_id\":\"stu-8821\",\"course_id\":\"crs-14\",\"item_instance_ids\":[\""
                + ITEM_1 + "\",\"" + ITEM_2 + "\"]}";

        ItemEquipRequested request = mapper.readValue(json, ItemEquipRequested.class);

        assertEquals("stu-8821", request.studentId());
        assertEquals("crs-14", request.courseCohortId());
        assertEquals(List.of(ITEM_1, ITEM_2), request.itemInstanceIds());
    }

    @Test
    void itemCreditedIsWrittenWithCourseId() throws Exception {
        JsonNode json = mapper.readTree(mapper.writeValueAsString(
                new ItemCreditedPayload("stu-8821", "crs-14", ITEM_1, "Escudo", "SHIELD", "ord-2305")));

        assertCourseKey(json);
    }

    @Test
    void itemEquipResultIsWrittenWithCourseId() throws Exception {
        JsonNode json = mapper.readTree(mapper.writeValueAsString(
                new ItemEquipResultPayload("evt-1", "stu-8821", "crs-14", List.of(ITEM_1), List.of())));

        assertCourseKey(json);
    }

    @Test
    void itemConsumedIsWrittenWithCourseId() throws Exception {
        JsonNode json = mapper.readTree(mapper.writeValueAsString(
                new ItemConsumedPayload("stu-8821", "crs-14", ITEM_1, "Escudo", "SHIELD", "chl-450",
                        ItemConsumedReason.CHARGES_EXHAUSTED)));

        assertCourseKey(json);
    }

    @Test
    void writtenPayloadRoundTripsThroughItsOwnJson() throws Exception {
        ItemCreditedPayload original =
                new ItemCreditedPayload("stu-8821", "crs-14", ITEM_1, "Escudo", "SHIELD", "ord-2305");

        ItemCreditedPayload copy = mapper.readValue(mapper.writeValueAsString(original), ItemCreditedPayload.class);

        assertEquals(original, copy);
    }

    private static void assertCourseKey(JsonNode json) {
        assertNotNull(json.get("course_id"));
        assertEquals("crs-14", json.get("course_id").asText());
        assertFalse(json.has("course_cohort_id"));
    }
}
