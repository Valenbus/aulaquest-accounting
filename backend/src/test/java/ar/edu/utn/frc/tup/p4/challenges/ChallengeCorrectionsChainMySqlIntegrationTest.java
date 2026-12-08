package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.support.AccountInvariants;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Chains of corrections of one attempt, against the real database (docs/test-plans/06, CMB-03 and CMB-04):
 * several rectifications that flip the verdict, and then the reversal of the attempt. The reversal undoes
 * the net state the last revision left, not the closure, and at the end the ledgers, the counters and the
 * charges of the shield still agree ({@link AccountInvariants} and the charge reconciliation of
 * docs/app_doc/inventory-reference.md, 4.5).
 * <p>CMB-01 and CMB-02 are already covered by {@code ChallengeRectificationMySqlIntegrationTest} and
 * {@code ChallengeRectificationLivesMySqlIntegrationTest}, whose Spring context this class shares.
 */
@TestPropertySource(properties = "app.challenges.rectification.enabled=true")
class ChallengeCorrectionsChainMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String RECTIFIED = "CHALLENGE_RESULT_RECTIFIED";
    private static final String REVERSED = "CHALLENGE_REVERSED";

    // CMB-03: the life lost by the last revision is the one the reversal gives back.
    @Test
    void aReversalAfterTwoFlipsUndoesTheLossOfTheLastRevisionAndEveryCoinAdjustment() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        AccountInvariants.Snapshot start = AccountInvariants.snapshot(jdbcTemplate, account.id());
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String closure = completed(account, attempt, "DISAPPROVE", "0", null);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        dispatch(CHALLENGES_EVENTS, RECTIFIED, MOTOR, account, rectification(account, attempt, 2, "APPROVED", "50.00"));
        dispatch(CHALLENGES_EVENTS, RECTIFIED, MOTOR, account, rectification(account, attempt, 3, "DISAPPROVE", "0"));
        assertAll("before the reversal: the third revision lost the life again",
                () -> assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives")),
                () -> assertEquals(1, intColumn(account, "total_lives_lost")),
                () -> assertBalance(account, "0.00"));
        String lastLoss = jdbcTemplate.queryForObject("SELECT id FROM lives_ledgers WHERE account_id = ?"
                + " AND movement_type = 'CHALLENGE_LOSS_ADJUSTMENT_DEBIT'", String.class, account.id().toString());
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, REVERSED, MOTOR, account, reversalOf(closure));

        assertAll(
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")),
                () -> assertEquals(0, intColumn(account, "total_lives_lost"), "the loss is forgotten for the ranking"),
                () -> assertEquals(lastLoss, jdbcTemplate.queryForObject("SELECT reversion_of_id FROM lives_ledgers"
                        + " WHERE account_id = ? AND movement_type = 'LIFE_REVERSAL'", String.class,
                        account.id().toString()), "it reverses the last entry of the loss family, not the closure"),
                () -> assertEquals(2, ledgerCount("coins_ledgers", account, "COINS_REVERSAL"),
                        "one reversal per adjustment, even if they add up to zero"),
                () -> assertBalance(account, "0.00"),
                () -> assertPublished(account, before, Map.of("MOVEMENT_REVERSED", 2, "LIFE_MOVEMENT_REVERSED", 1,
                        "LIQUIDATION_REVERSED", 1)));
        AccountInvariants.assertHoldSince(jdbcTemplate, start);

        // A reversed attempt admits no more rectifications.
        dispatch(CHALLENGES_EVENTS, RECTIFIED, MOTOR, account, rectification(account, attempt, 4, "APPROVED", "50.00"));
        assertEquals("ATTEMPT_ALREADY_REVERSED", outboxPayload(account, "LIQUIDATION_ADJUSTMENT_REJECTED")
                .get("reason").asText());
        AccountInvariants.assertHoldSince(jdbcTemplate, start);
    }

    // CMB-04: three revisions move the charge of the shield back and forth; the reversal gives back the net.
    @Test
    void aReversalAfterThreeFlipsWithAShieldGivesBackTheNetChargeAndTheChargesReconcile() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, TWO_CHARGE_ITEM, SHIELD, ABSORB_FAILURE);
        AccountInvariants.Snapshot start = AccountInvariants.snapshot(jdbcTemplate, account.id());
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String closure = completed(account, attempt, "APPROVED", "50.00", shield);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        assertEquals(2, remainingUses(shield), "an approval keeps the shield");

        dispatch(CHALLENGES_EVENTS, RECTIFIED, MOTOR, account, rectification(account, attempt, 2, "DISAPPROVE", "0"));
        assertEquals(1, remainingUses(shield), "a disapproval spends a charge instead of the life");
        dispatch(CHALLENGES_EVENTS, RECTIFIED, MOTOR, account, rectification(account, attempt, 3, "APPROVED", "50.00"));
        assertEquals(2, remainingUses(shield), "an approval gives it back");
        dispatch(CHALLENGES_EVENTS, RECTIFIED, MOTOR, account, rectification(account, attempt, 4, "DISAPPROVE", "0"));
        assertAll("before the reversal",
                () -> assertEquals(1, remainingUses(shield)),
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"), "the shield saved the life"),
                () -> assertBalance(account, "0.00"));

        dispatch(CHALLENGES_EVENTS, REVERSED, MOTOR, account, reversalOf(closure));

        assertAll(
                () -> assertEquals(2, remainingUses(shield), "the net charge the attempt spent comes back"),
                () -> assertEquals("EQUIPPED", itemStatus(shield)),
                () -> assertEquals(1, transitions(shield, "CHARGE_RESTORED")),
                () -> assertEquals(4, ledgerCount("coins_ledgers", account, "COINS_REVERSAL"),
                        "the credit and the three adjustments"),
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")),
                () -> assertEquals(0, ledgerRows("lives_ledgers", account), "no life ever moved"),
                () -> assertEquals(0, chargeDifference(shield), "max_charges - remaining_uses equals the registry"));
        AccountInvariants.assertHoldSince(jdbcTemplate, start);
    }

    // ---- helpers ---------------------------------------------------------------------------

    private int transitions(UUID item, String type) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_item_transitions WHERE item_id = ?"
                + " AND transition_type = ?", Integer.class, item.toString(), type);
    }

    /**
     * The charge reconciliation of inventory-reference.md, 4.5, for one item: the charges spent according to
     * the item minus the ones the registry explains. Zero when they agree.
     */
    private int chargeDifference(UUID item) {
        return jdbcTemplate.queryForObject("SELECT (i.max_charges - i.remaining_uses) - COALESCE(SUM("
                + " CASE WHEN t.charge_spent = 1 THEN 1"
                + " WHEN t.transition_type IN ('CHARGE_RESTORED', 'RECTIFICATION_RESTORED') THEN -1 ELSE 0 END), 0)"
                + " FROM inventory_items i LEFT JOIN inventory_item_transitions t ON t.item_id = i.id"
                + " WHERE i.id = ? GROUP BY i.id, i.max_charges, i.remaining_uses", Integer.class, item.toString());
    }
}
