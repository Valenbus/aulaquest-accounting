package ar.edu.utn.frc.tup.p4.challenges;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The factor of a boost against the real database (tpi-accounting#439): Mercado sends it in
 * ITEM_CONFIRMED, it is stored with the unit and Motor gets it back in reserved_items.
 * Everything goes through the common dispatcher and the reservation route, as in production.
 */
class ReservedItemMultiplierMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String XP = "BOOST_XP";
    private static final String COINS = "BOOST_COINS";
    private static final String SHIELD_EFFECT = "ABSORB_FAILURE";
    private static final String NO_FIELD = "";
    private static final String ONE_ITEM_AT_MOST = """
            {"items_allowed": true, "max_items": 1}""";

    /** Decimals read as they came: the default mapper would read 1.10 as a double. */
    private final ObjectMapper exactReader = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    @Test
    void theFactorGoesFromThePurchaseToTheReservationWithoutLosingPrecision() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID xp = buyAndEquip(account, XP, "1.10");
        UUID coins = buyAndEquip(account, COINS, "2.75");

        assertEquals(new BigDecimal("1.10"), storedFactor(xp));
        assertEquals(new BigDecimal("2.75"), storedFactor(coins));
        assertEquals(new BigDecimal("2.75"), auditedFactor(coins));

        JsonNode reserved = reservedItems(reserve(account, UUID.randomUUID().toString()));

        assertEquals(2, reserved.size());
        assertReserved(reserved, xp, XP, "1.10");
        assertReserved(reserved, coins, COINS, "2.75");
    }

    @Test
    void aRetryAnswersTheSameInstancesEffectsAndFactors() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID xp = buyAndEquip(account, XP, "1.10");
        UUID coins = buyAndEquip(account, COINS, "2.75");
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        JsonNode retry = reservedItems(reserve(account, attempt));

        assertEquals(2, retry.size());
        assertReserved(retry, xp, XP, "1.10");
        assertReserved(retry, coins, COINS, "2.75");
    }

    @Test
    void aShieldIsStoredAndReservedWithoutAFactorEvenIfTheMessageBringsOne() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquip(account, SHIELD_EFFECT, "2.00");

        assertNull(storedFactor(shield));

        JsonNode item = reservedItems(reserve(account, UUID.randomUUID().toString())).get(0);

        assertEquals(shield.toString(), item.get("item_instance_id").asText());
        assertEquals(SHIELD_EFFECT, item.get("effect").asText());
        assertTrue(item.get("multiplier").isNull());
    }

    @ParameterizedTest
    @ValueSource(strings = {NO_FIELD, "null", "\"2.00\"", "1", "0.99", "1.005", "10000.00", "1e400"})
    void anInvalidFactorIsNotCreditedAndMarketIsAnsweredWithInvalidItem(String factor) throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String order = UUID.randomUUID().toString();

        // A failure here would go to the retries and the DLT: the dispatch has to end normally.
        dispatch(MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, account, confirmed(account, order, COINS, factor));

        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_items WHERE order_id = ?",
                Integer.class, order));
        JsonNode failure = outboxPayload(account, "ITEM_CREDIT_FAILED");
        assertEquals("INVALID_ITEM", failure.get("reason").asText());
        assertEquals(order, failure.get("source_reference_id").asText());
    }

    @Test
    void aBoostWithoutAFactorStaysEquippedWithItsChargesAndTheRestIsReserved() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID old = buyAndEquipBoostWithoutFactor(account, COINS);
        UUID shield = buyAndEquip(account, SHIELD_EFFECT, "null");
        int chargesBefore = remainingUses(old);

        JsonNode reserved = reservedItems(reserve(account, UUID.randomUUID().toString()));

        assertThat(instances(reserved)).containsExactly(shield.toString());
        assertEquals("EQUIPPED", itemStatus(old));
        assertEquals(chargesBefore, remainingUses(old));
        assertNull(reservedChallengeId(old));
        assertEquals(0, reservedTransitions(old));
    }

    @Test
    void aNewBoostWinsOverAnOlderOneWithoutAFactorOfTheSameEffect() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID old = buyAndEquipBoostWithoutFactor(account, COINS);
        // Equipping rejects the same effect twice in a row, so two of them in one row only exist
        // in data written before that check: the old boost is moved out and back by hand.
        jdbcTemplate.update("UPDATE inventory_items SET equipped_row = 'THEORETICAL' WHERE id = ?", old.toString());
        UUID bought = buyAndEquip(account, COINS, "2.75", "\"ALL\"", "PRACTICAL");
        jdbcTemplate.update("UPDATE inventory_items SET equipped_row = 'PRACTICAL' WHERE id = ?", old.toString());

        JsonNode reserved = reservedItems(reserve(account, UUID.randomUUID().toString()));

        assertThat(instances(reserved)).containsExactly(bought.toString());
        assertEquals("EQUIPPED", itemStatus(old));
    }

    @Test
    void aBoostWithoutAFactorDoesNotTakeThePlaceOfTheOnlyAllowedItem() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID old = buyAndEquipBoostWithoutFactor(account, XP);
        UUID bought = buyAndEquip(account, COINS, "2.75");

        JsonNode reserved = reservedItems(reserveRaw(account.course(), """
                {"student_id": "%s", "challenge_id": "%s", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL", "life_at_stake": true, "item_filter": %s}
                """.formatted(account.student(), UUID.randomUUID(), ONE_ITEM_AT_MOST)));

        assertThat(instances(reserved)).containsExactly(bought.toString());
        assertEquals("EQUIPPED", itemStatus(old));
    }

    /** Known limit: an item reserved before the change has no factor to answer, and it stays reserved. */
    @Test
    void anItemAlreadyReservedWithoutAFactorIsAnsweredInNullOnARetry() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID boost = buyAndEquip(account, COINS, "2.75");
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        jdbcTemplate.update("UPDATE inventory_items SET multiplier = NULL WHERE id = ?", boost.toString());

        JsonNode item = reservedItems(reserve(account, attempt)).get(0);

        assertEquals(boost.toString(), item.get("item_instance_id").asText());
        assertTrue(item.get("multiplier").isNull());
        assertEquals("RESERVED", itemStatus(boost));
    }

    @Test
    void theClosureCreditsTheTotalMotorSendsWithoutMultiplyingIt() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID boost = buyAndEquip(account, COINS, "2.75");
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        BigDecimal before = totalBalance(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "100", boost));

        assertThat(totalBalance(account)).isEqualByComparingTo(before.add(new BigDecimal("100")));
        assertEquals("CONSUMED", itemStatus(boost));
    }

    /**
     * Mercado's ITEM_CONFIRMED with a chosen factor, then the student equips the item.
     * @param factor the JSON value of the multiplier
     * @return the id of the equipped instance
     */
    private UUID buyAndEquip(Fixture account, String effect, String factor) {
        return buyAndEquip(account, effect, factor, "\"ALL\"", "PRACTICAL");
    }

    private UUID buyAndEquip(Fixture account, String effect, String factor, String scope, String row) {
        String order = UUID.randomUUID().toString();
        dispatch(MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, account, confirmed(account, order, effect, factor, scope));
        UUID item = UUID.fromString(jdbcTemplate.queryForObject("SELECT id FROM inventory_items WHERE order_id = ?",
                String.class, order));
        dispatch(ACCOUNTING_EVENTS, "ITEM_EQUIP_REQUESTED", ROADMAP, account, """
                {"student_id": "%s", "course_id": "%s", "item_instance_ids": ["%s"], "row": "%s"}
                """.formatted(account.student(), account.course(), item, row));
        assertEquals("EQUIPPED", itemStatus(item));
        return item;
    }

    private static String confirmed(Fixture account, String order, String effect, String factor) {
        return confirmed(account, order, effect, factor, "\"ALL\"");
    }

    private static String confirmed(Fixture account, String order, String effect, String factor, String scope) {
        String multiplier = NO_FIELD.equals(factor) ? NO_FIELD : ", \"multiplier\": " + factor;
        return """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "catalog_item_id": "%s",
                 "item_name": "Item", "item_type": "%s", "effect": "%s", "usable_in_exams": true, "max_charges": 1,
                 "applicable_challenge_scope": %s%s}
                """.formatted(account.student(), account.course(), order, SINGLE_CHARGE_ITEM, effect, effect,
                scope, multiplier);
    }

    private JsonNode reservedItems(ResultActions reservation) throws Exception {
        String body = reservation.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return exactReader.readTree(body).get("reserved_items");
    }

    private static void assertReserved(JsonNode reserved, UUID instance, String effect, String factor) {
        JsonNode item = null;
        for (JsonNode candidate : reserved) {
            if (instance.toString().equals(candidate.get("item_instance_id").asText())) {
                item = candidate;
            }
        }
        assertThat(item).isNotNull();
        assertEquals(effect, item.get("effect").asText());
        assertTrue(item.get("multiplier").isNumber());
        assertThat(item.get("multiplier").decimalValue()).isEqualByComparingTo(factor);
    }

    private static List<String> instances(JsonNode reserved) {
        List<String> ids = new ArrayList<>();
        reserved.forEach(item -> ids.add(item.get("item_instance_id").asText()));
        return ids;
    }

    private BigDecimal storedFactor(UUID item) {
        return jdbcTemplate.queryForObject("SELECT multiplier FROM inventory_items WHERE id = ?", BigDecimal.class,
                item.toString());
    }

    private BigDecimal auditedFactor(UUID item) {
        return jdbcTemplate.queryForObject("SELECT multiplier FROM inventory_items_audit WHERE id = ?"
                + " ORDER BY version DESC LIMIT 1", BigDecimal.class, item.toString());
    }

    private int reservedTransitions(UUID item) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_item_transitions WHERE item_id = ?"
                + " AND transition_type = 'RESERVED'", Integer.class, item.toString());
    }
}
