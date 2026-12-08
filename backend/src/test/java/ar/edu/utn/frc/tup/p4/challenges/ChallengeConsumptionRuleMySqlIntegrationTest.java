package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The consumption rule of a boost against the real database (tpi-accounting#148, Fase 3):
 * Mercado sends it in ITEM_CONFIRMED, it is stored with the item, and at the close of the
 * attempt a CONSUME_ON_PASS_ONLY boost that Motor listed spends a charge only when the
 * attempt is approved. Everything goes through the common dispatcher and the reservation
 * route, as in production.
 */
class ChallengeConsumptionRuleMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String COMPLETED = "CHALLENGE_COMPLETED";
    private static final int CHARGES = 2;

    /** A reversal row points at its original, so the fixture deletes the reversals first. */
    @Override
    protected void deleteDomainData(UUID accountId) {
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL",
                accountId.toString());
        super.deleteDomainData(accountId);
    }

    @Test
    void aPassOnlyBoostIsKeptWithItsChargesWhenTheAttemptIsDisapproved() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID boost = buyAndEquipBoost(account, "CONSUME_ON_PASS_ONLY");
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, COMPLETED, MOTOR, account,
                    completed(account, attempt, "DISAPPROVE", "0", boost));

            assertThat(audit.lines("BOOST_KEPT_ATTEMPT_DISAPPROVED")).singleElement().satisfies(line ->
                    assertThat(AuditLogCapture.fields(line)).containsEntry("accountId", account.id().toString())
                            .containsEntry("reference", attempt)
                            .containsEntry("items", "1"));
        }

        assertEquals("EQUIPPED", itemStatus(boost));
        assertEquals(CHARGES, remainingUses(boost));
        assertNull(reservedChallengeId(boost));
        // The rule only decides the item: the life is lost as in any disapproval without a shield.
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
    }

    @Test
    void withAShieldThePassOnlyBoostIsKeptAndOnlyTheShieldSpendsToSaveTheLife() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, InventoryItemFixtures.SHIELD, InventoryItemFixtures.ABSORB_FAILURE);
        UUID boost = buyAndEquipBoost(account, "CONSUME_ON_PASS_ONLY");
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String closure = completed(account, attempt, "DISAPPROVE", "0", boost)
                .replace("\"" + boost + "\"", "\"" + shield + "\", \"" + boost + "\"");

        dispatch(CHALLENGES_EVENTS, COMPLETED, MOTOR, account, closure);

        assertEquals("SHIELD_APPLIED", holdReleaseReason(account, attempt));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals("CONSUMED", itemStatus(shield));
        assertEquals("EQUIPPED", itemStatus(boost));
        assertEquals(CHARGES, remainingUses(boost));
    }

    @Test
    void reversingADisapprovalWithAKeptBoostGivesBackTheLifeAndNoCharge() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID boost = buyAndEquipBoost(account, "CONSUME_ON_PASS_ONLY");
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String closure = completed(account, attempt, "DISAPPROVE", "0", boost);
        dispatch(CHALLENGES_EVENTS, COMPLETED, MOTOR, account, closure);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));

        assertEquals(1, outboxEventTypes(account).getOrDefault("LIQUIDATION_REVERSED", 0));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(CHARGES, remainingUses(boost), "the kept boost spent no charge, so none comes back");
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_item_transitions"
                + " WHERE item_id = ? AND transition_type = 'CHARGE_RESTORED'", Integer.class, boost.toString()));
    }

    @Test
    void aPassOnlyBoostSpendsAChargeWhenTheAttemptIsApproved() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID boost = buyAndEquipBoost(account, "CONSUME_ON_PASS_ONLY");
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, COMPLETED, MOTOR, account, completed(account, attempt, "APPROVED", "10", boost));

        assertEquals("EQUIPPED", itemStatus(boost));
        assertEquals(CHARGES - 1, remainingUses(boost));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "ALWAYS_CONSUME")
    void aBoostThatAlwaysConsumesOrHasNoRuleSpendsAChargeOnADisapproval(String rule) throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID boost = buyAndEquipBoost(account, rule);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, COMPLETED, MOTOR, account, completed(account, attempt, "DISAPPROVE", "0", boost));

        assertEquals("EQUIPPED", itemStatus(boost));
        assertEquals(CHARGES - 1, remainingUses(boost));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"CONSUME_ON_FRIDAYS\"", "{\"rule\": \"ALWAYS_CONSUME\"}"})
    void anUnknownRuleIsNotCreditedAndMarketIsAnsweredWithInvalidItem(String ruleJson) throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String orderId = UUID.randomUUID().toString();

        dispatch(MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, account, itemConfirmed(account, orderId, ruleJson));

        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_items WHERE order_id = ?",
                Integer.class, orderId));
        JsonNode failure = outboxPayload(account, "ITEM_CREDIT_FAILED");
        assertEquals("INVALID_ITEM", failure.get("reason").asText());
        assertEquals(orderId, failure.get("source_reference_id").asText());
    }

    /**
     * Mercado's ITEM_CONFIRMED of a PER_EXAM boost with two charges, then the student
     * equips it, like {@code buyAndEquipItem} but with the consumption rule.
     * @param rule the consumption_rule to send, or null to send it in null
     * @return the id of the equipped instance
     */
    private UUID buyAndEquipBoost(Fixture account, String rule) {
        String orderId = UUID.randomUUID().toString();
        dispatch(MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, account,
                itemConfirmed(account, orderId, rule == null ? "null" : "\"" + rule + "\""));
        UUID item = UUID.fromString(jdbcTemplate.queryForObject("SELECT id FROM inventory_items WHERE order_id = ?",
                String.class, orderId));
        assertEquals(rule, jdbcTemplate.queryForObject("SELECT consumption_rule FROM inventory_items WHERE id = ?",
                String.class, item.toString()));
        dispatch(ACCOUNTING_EVENTS, "ITEM_EQUIP_REQUESTED", ROADMAP, account, """
                {"student_id": "%s", "course_id": "%s", "item_instance_ids": ["%s"], "row": "PRACTICAL"}
                """.formatted(account.student(), account.course(), item));
        assertEquals("EQUIPPED", itemStatus(item));
        return item;
    }

    private static String itemConfirmed(Fixture account, String orderId, String ruleJson) {
        return """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "catalog_item_id": "77",
                 "item_name": "Boost de monedas x2", "item_type": "BOOST_COINS", "effect": "BOOST_COINS",
                 "usable_in_exams": true, "max_charges": %d, "applicable_challenge_scope": "ALL", "multiplier": 2.00,
                 "duration_minutes": null, "consumption_rule": %s}
                """.formatted(account.student(), account.course(), orderId, CHARGES, ruleJson);
    }
}
