package ar.edu.utn.frc.tup.p4.challenges;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Contract test with saved messages of Mercado and Motor (not end to end: the
 * ends are copies tied to a commit, see the READMEs of the two folders).
 * Mercado's {@code ITEM_CONFIRMED} goes through the real handler, the student
 * equips the items, and Motor's reservation request, with the effects already
 * translated, goes through the real endpoint.
 */
class ItemEffectContractMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String MARKET_DIR = "challenges/market/";
    private static final String MOTOR_DIR = "challenges/motor-reservation/";
    private static final String SHIELD_CONFIRMED = MARKET_DIR + "item-confirmed-shield.json";
    private static final String BOOST_CONFIRMED = MARKET_DIR + "item-confirmed-boost-xp.json";
    private static final String ALLOWING_SHIELD = MOTOR_DIR + "reservation-allowing-shield.json";
    private static final String ALLOWING_BOOST = MOTOR_DIR + "reservation-allowing-boost-xp.json";
    private static final String EXAM = MOTOR_DIR + "reservation-exam.json";
    private static final String NOT_EXAM = MOTOR_DIR + "reservation-not-exam.json";
    /** Row of the backpack of the reservations of Motor, which are THEORETICAL. */
    private static final String THEORETICAL_ROW = "THEORETICAL";
    /** Row of the reservations of {@code reserve}, which are PRACTICAL. */
    private static final String PRACTICAL_ROW = "PRACTICAL";

    @Test
    void allowingAbsorbFailureReservesOnlyTheShield() throws Exception {
        Fixture account = account(3);
        UUID shield = buyAndEquipFrom(account, SHIELD_CONFIRMED);
        UUID boost = buyAndEquipFrom(account, BOOST_CONFIRMED);

        reserveRaw(account.course(), motorRequest(ALLOWING_SHIELD, account))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(shield.toString()));

        assertEquals("RESERVED", itemStatus(shield));
        assertEquals("EQUIPPED", itemStatus(boost));
    }

    @Test
    void allowingBoostXpReservesOnlyTheBoost() throws Exception {
        Fixture account = account(3);
        UUID shield = buyAndEquipFrom(account, SHIELD_CONFIRMED);
        UUID boost = buyAndEquipFrom(account, BOOST_CONFIRMED);

        reserveRaw(account.course(), motorRequest(ALLOWING_BOOST, account))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(boost.toString()));

        assertEquals("EQUIPPED", itemStatus(shield));
        assertEquals("RESERVED", itemStatus(boost));
    }

    @Test
    void withoutAnItemFilterBothEffectsAreReserved() throws Exception {
        Fixture account = account(3);
        UUID shield = buyAndEquipFrom(account, SHIELD_CONFIRMED, true, PRACTICAL_ROW);
        UUID boost = buyAndEquipFrom(account, BOOST_CONFIRMED, true, PRACTICAL_ROW);

        reserve(account, UUID.randomUUID().toString(), false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(2));

        assertEquals("RESERVED", itemStatus(shield));
        assertEquals("RESERVED", itemStatus(boost));
    }

    @Test
    void theSameEffectInTheOtherRowIsNotReserved() throws Exception {
        // Equipping rejects the same effect twice in one row (DUPLICATE_EFFECT_IN_ROW), and
        // since EXERCISES_ONLY is gone (tpi-market#352) only one row enters a challenge.
        Fixture account = account(3);
        UUID first = buyAndEquipFrom(account, SHIELD_CONFIRMED, true, PRACTICAL_ROW);
        UUID second = buyAndEquipFrom(account, SHIELD_CONFIRMED, true, THEORETICAL_ROW);

        reserve(account, UUID.randomUUID().toString(), false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1));

        assertEquals(List.of("RESERVED", "EQUIPPED"), List.of(itemStatus(first), itemStatus(second)));
    }

    @Test
    void anExamRequestLeavesTheItemNotUsableInExamsEquipped() throws Exception {
        Fixture account = account(3);
        UUID shield = buyAndEquipFrom(account, SHIELD_CONFIRMED, false, THEORETICAL_ROW);
        UUID boost = buyAndEquipFrom(account, BOOST_CONFIRMED);

        reserveRaw(account.course(), motorRequest(EXAM, account))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(boost.toString()));

        assertEquals("EQUIPPED", itemStatus(shield));
        assertEquals("RESERVED", itemStatus(boost));
    }

    @Test
    void aNotExamRequestReservesTheItemNotUsableInExams() throws Exception {
        Fixture account = account(3);
        UUID shield = buyAndEquipFrom(account, SHIELD_CONFIRMED, false, THEORETICAL_ROW);
        UUID boost = buyAndEquipFrom(account, BOOST_CONFIRMED);

        reserveRaw(account.course(), motorRequest(NOT_EXAM, account))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(2));

        assertEquals("RESERVED", itemStatus(shield));
        assertEquals("RESERVED", itemStatus(boost));
    }

    @Test
    void aRequestWithoutIsExamReservesTheItemNotUsableInExams() throws Exception {
        Fixture account = account(3);
        UUID shield = buyAndEquipFrom(account, SHIELD_CONFIRMED, false, THEORETICAL_ROW);
        UUID boost = buyAndEquipFrom(account, BOOST_CONFIRMED);

        reserveRaw(account.course(), motorRequest(ALLOWING_SHIELD, account))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(shield.toString()));

        assertEquals("RESERVED", itemStatus(shield));
        assertEquals("EQUIPPED", itemStatus(boost));
    }

    /**
     * Credits the item of a saved Mercado message through the real handler
     * and equips it, with the ids of {@code account}.
     * @param account account that receives the item
     * @param resource classpath of the saved message
     * @return the id of the equipped item instance
     * @throws IOException if the saved message cannot be read
     */
    private UUID buyAndEquipFrom(Fixture account, String resource) throws IOException {
        return buyAndEquipFrom(account, resource, true, THEORETICAL_ROW);
    }

    /**
     * Same as above, but replaces usable_in_exams of the saved message inside
     * the test, so the stored fixture stays untouched, and equips the item in a
     * chosen row.
     * @param account account that receives the item
     * @param resource classpath of the saved message
     * @param usableInExams usable_in_exams of the message (tpi-market#352)
     * @param row row of the backpack where the item is equipped
     * @return the id of the equipped item instance
     * @throws IOException if the saved message cannot be read
     */
    private UUID buyAndEquipFrom(Fixture account, String resource, boolean usableInExams, String row)
            throws IOException {
        JsonNode envelope = readJson(resource);
        String orderId = UUID.randomUUID().toString();
        ObjectNode payload = ((ObjectNode) envelope.get("payload")).deepCopy();
        payload.put("usable_in_exams", usableInExams);
        payload.put("student_id", account.student());
        payload.put("course_id", account.course());
        payload.put("order_id", orderId);
        dispatch(MARKET_EVENTS, envelope.get("event_type").asText(), envelope.get("producer").asText(),
                account, payload.toString());
        UUID item = UUID.fromString(jdbcTemplate.queryForObject(
                "SELECT id FROM inventory_items WHERE order_id = ?", String.class, orderId));
        assertEquals(payload.get("effect").asText(), jdbcTemplate.queryForObject(
                "SELECT item_effect FROM inventory_items WHERE id = ?", String.class, item.toString()));
        dispatch(ACCOUNTING_EVENTS, "ITEM_EQUIP_REQUESTED", ROADMAP, account, """
                {"student_id": "%s", "course_id": "%s", "item_instance_ids": ["%s"], "row": "%s"}
                """.formatted(account.student(), account.course(), item, row));
        assertEquals("EQUIPPED", itemStatus(item));
        return item;
    }

    private String motorRequest(String resource, Fixture account) throws IOException {
        return readText(resource)
                .replace("__STUDENT_ID__", account.student())
                .replace("__ATTEMPT_ID__", UUID.randomUUID().toString());
    }

    private JsonNode readJson(String resource) throws IOException {
        return mapper.readTree(readText(resource));
    }

    private static String readText(String resource) throws IOException {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
