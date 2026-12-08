package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationStatus;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
import ar.edu.utn.frc.tup.p4.support.AccountInvariants;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Edges of the reservation and of the holds, end to end, that the existing tests only cover in parts
 * (docs/test-plans/04 RSV-01, 06, 09, 24; 03 HLD-04, 05, 42; 06 REV-13; 07 LIV-30; 11 AUD-01, 07).
 */
class ReservationAndHoldEdgesEndToEndMySqlIntegrationTest extends AbstractAccountingEndToEndTest {

    private static final String ORG = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final String BOOST = InventoryItemFixtures.BOOST_COINS;
    private static final String BOOST_EFFECT = InventoryItemFixtures.BOOST_COINS_EFFECT;

    @Autowired
    private LivesReconciliationService livesReconciliation;

    // RSV-01: everything the selection decides, in one reservation.
    @Test
    void aReservationTakesOneItemPerEffectInScopeAndNothingThatIsNotEquipped() throws Exception {
        Fixture account = richAccount();
        UUID oldShield = item(account, SHIELD, ABSORB_FAILURE, "ALL");
        UUID newShield = item(account, SHIELD, ABSORB_FAILURE, "THEORETICAL_ONLY");
        UUID allScopeBoost = item(account, BOOST, BOOST_EFFECT, "ALL");
        UUID practical = item(account, BOOST, "BOOST_XP", "PRACTICAL_ONLY");
        UUID notEquipped = item(account, BOOST, "OTHER_EFFECT", "ALL");
        equip(account, ORG, oldShield, newShield, allScopeBoost, practical);
        String attempt = UUID.randomUUID().toString();

        String body = reserve(account, attempt)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.life_hold_id").isNotEmpty())
                .andExpect(jsonPath("$.reserved_items.length()").value(3))
                .andExpect(jsonPath("$.expires_at").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        assertFalse(body.contains(newShield.toString()), body);
        assertAll(
                () -> assertEquals(1, intColumn(account, "reserved_lives")),
                () -> assertEquals(attempt, reservedChallengeId(oldShield)),
                () -> assertEquals(attempt, reservedChallengeId(allScopeBoost)),
                () -> assertEquals(attempt, reservedChallengeId(practical)),
                () -> assertEquals("EQUIPPED", itemStatus(newShield), "only the row of the challenge"),
                () -> assertEquals("AVAILABLE", itemStatus(notEquipped), "only what is equipped"),
                () -> assertEquals(3, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_item_transitions"
                        + " WHERE challenge_id = ? AND transition_type = 'RESERVED'", Integer.class, attempt)));
    }

    // RSV-06
    @Test
    void anIsExamThatIsNotABooleanIsAnInvalidRequest() throws Exception {
        Fixture account = richAccount();
        for (String value : List.of("\"true\"", "1", "null")) {
            String body = reserveBody(account, UUID.randomUUID().toString(), true);
            body = body.substring(0, body.lastIndexOf('}')) + ", \"is_exam\": " + value + "}";

            reserveRaw(account.course(), body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));
        }
        assertEquals(0, holdCount(account), "nothing reserved");
    }

    // RSV-09
    @Test
    void anItemOfAnotherContentTypeStaysEquipped() throws Exception {
        Fixture account = richAccount();
        UUID theoretical = item(account, BOOST, BOOST_EFFECT, "THEORETICAL_ONLY");
        equip(account, ORG, theoretical);

        reserve(account, UUID.randomUUID().toString()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items").isEmpty());

        assertEquals("EQUIPPED", itemStatus(theoretical));
    }

    // RSV-24 (#515, HOLD-01): a recovery never puts a life at stake.
    @Test
    void aRecoveryReservationWithLifeAtStakeIsRejectedAndWritesNoHold() throws Exception {
        Fixture account = richAccount();
        String attempt = UUID.randomUUID().toString();

        reserveRaw(account.course(), reserveBody(account, attempt, true).replace("\"NORMAL\"", "\"LIVES\""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));

        assertEquals(0, holdCount(account));
    }

    @Test
    void aRecoveryReservationWithoutLifeAtStakeIsAcceptedWithoutHold() throws Exception {
        Fixture account = richAccount();
        String attempt = UUID.randomUUID().toString();

        reserveRaw(account.course(), reserveBody(account, attempt, false).replace("\"NORMAL\"", "\"LIVES\""))
                .andExpect(status().isCreated());

        assertEquals(0, holdCount(account));
    }

    // HLD-04 and HLD-05
    @Test
    void aHoldCanTakeExactlyWhatIsAvailableAndAnInvalidAmountIsRejected() {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        credit(account, "100.00");
        for (String amount : List.of("0", "-1.00", "1.234")) {
            assertEquals("INVALID_AMOUNT", holdRejection(account, amount), amount);
        }

        assertEquals("INSUFFICIENT_BALANCE", holdRejection(account, "100.01"));
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account,
                holdCreate(account, UUID.randomUUID().toString(), "100.00"));

        assertEquals(0, new BigDecimal("100.00").compareTo(jdbcTemplate.queryForObject("SELECT reserved_balance FROM"
                + " student_accounts WHERE id = ?", BigDecimal.class, account.id().toString())));
        assertEquals("INSUFFICIENT_BALANCE", holdRejection(account, "0.01"));
    }

    // HLD-42: the batch is checked against what Market lists; a wrong list or total charges nobody.
    @Test
    void aBatchWithAHoldOfAnotherOrderOrAnotherTotalChargesNobody() throws Exception {
        String course = UUID.randomUUID().toString();
        Fixture first = enroll(ORG, UUID.randomUUID().toString(), course);
        Fixture second = enroll(ORG, UUID.randomUUID().toString(), course);
        credit(first, "100.00");
        credit(second, "100.00");
        String goal = UUID.randomUUID().toString();
        String firstHold = contribute(first, goal, "30.00");
        String secondHold = contribute(second, goal, "45.00");
        String unrelated = UUID.randomUUID().toString();
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, first, holdCreate(first, unrelated, "1.00"));

        List<String> ids = List.of(
                charge(first, goal, course, "76.00", firstHold, secondHold, holdOf(unrelated)),
                charge(first, goal, course, "99.00", firstHold, secondHold));

        assertEquals(ids.stream().map(id -> "COLLECTIVE_PURCHASE_REJECTED HOLD_SET_MISMATCH " + id).toList(),
                goalAnswers(goal));
        assertBalance(first, "100.00");
        assertBalance(second, "100.00");
        assertEquals(0, ledgerCount("coins_ledgers", first, "COLLECTIVE_PURCHASE_DEBIT"));
    }

    // REV-13: Motor may list more than was spent (a listed shield is not always spent).
    @Test
    void aReversalThatListsAnItemTheAttemptDidNotSpendIsStillApplied() throws Exception {
        Fixture account = richAccount();
        UUID shield = buyAndEquipShield(account, ORG, "10.00", 1);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", shield));
        assertEquals(1, remainingUses(shield), "an approval does not spend the shield");

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversalOf(completed(account, attempt, "APPROVED", "50.00", shield)));

        assertEquals(1, ledgerCount("coins_ledgers", account, "COINS_REVERSAL"));
    }

    // LIV-30: an account opened by a real enrollment reconciles in absolute values after every kind of movement.
    @Test
    void anAccountWithACompleteHistoryOfLivesReconciles() throws Exception {
        CohortLivesStub.answer(lifeParameters, 3, 3);
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        // A loss, reversed at the maximum after a purchase: its entry is worth 0 and the loss is undone anyway.
        String lost = UUID.randomUUID().toString();
        reserve(account, lost).andExpect(status().isCreated());
        String closure = completed(account, lost, "DISAPPROVE", "0", null);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        dispatch(MARKET_EVENTS, "LIFE_PURCHASE_CONFIRMED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "quantity": 1}
                """.formatted(account.student(), account.course(), UUID.randomUUID()));
        assertEquals(3, intColumn(account, "current_lives"));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));
        // A loss rectified to approved and back, and a recovery that takes its life again.
        String graded = UUID.randomUUID().toString();
        reserve(account, graded).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, graded, "DISAPPROVE", "0", null));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, graded, 2, "APPROVED", "0"));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, graded, 3, "DISAPPROVE", "0"));
        String recovered = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, recovered, "APPROVED"));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, recovered, 2, "DISAPPROVE", "0"));

        assertEquals(LivesReconciliationStatus.CONSISTENT, livesReconciliation.reconcileAccount(account.id()).status());
        assertEquals(1, ledgerCount("lives_ledgers", account, "LIFE_REVERSAL"));
        AccountInvariants.assertHoldSince(jdbcTemplate, AccountInvariants.snapshot(jdbcTemplate, account.id()));
    }

    // AUD-01 and AUD-07
    @Test
    void theAuditTrailTellsWhoDidWhatNewestFirstWithoutTheFreeTextOfMotor() throws Exception {
        Fixture account = richAccount();
        String attempt = UUID.randomUUID().toString();
        String closure = completed(account, attempt, "APPROVED", "50.00", null);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, attempt, 2, "DISAPPROVE", "0"));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));

        String body = mvc.perform(asAdmin(get(API + "/courses/{c}/accounts/{s}/audit-trail", account.course(),
                        account.student()), ORG).param("size", "100"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        Set<String> actions = new HashSet<>();
        List<String> dates = new ArrayList<>();
        for (JsonNode line : mapper.readTree(body).get("content")) {
            actions.add(line.path("action").asText());
            dates.add(line.path("created_datetime").asText());
            assertAll(line.path("action").asText(),
                    () -> assertFalse(line.path("actor_type").asText().isBlank()),
                    () -> assertFalse(line.path("actor").asText().isBlank()),
                    () -> assertFalse(line.path("result").asText().isBlank()));
        }
        assertTrue(actions.containsAll(Set.of("LIQUIDATION_APPLIED", "CHALLENGE_RESULT_ADJUSTED",
                "LIQUIDATION_REVERSED")), actions.toString());
        List<String> newestFirst = new ArrayList<>(dates);
        newestFirst.sort(Comparator.reverseOrder());
        assertEquals(newestFirst, dates);
        assertFalse(body.contains("grade corrected by the professor"), "never the free text of Motor");
        assertFalse(body.contains("Intento invalidado"), "the reason of a reversal stays in the ledger");
    }

    // ---- helpers ---------------------------------------------------------------------------

    private Fixture richAccount() {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        credit(account, "500.00");
        return account;
    }

    /** A paid item, not equipped: its order has a COMMITTED hold, so it can be equipped. */
    private UUID item(Fixture account, String type, String effect, String scope) {
        String order = UUID.randomUUID().toString();
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account, holdCreate(account, order, "1.00"));
        dispatch(ACCOUNTING_EVENTS, "HOLD_CONFIRM_REQUESTED", MARKET, account,
                "{\"hold_id\": \"" + holdOf(order) + "\"}");
        dispatch(MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "catalog_item_id": "%s",
                 "item_name": "Item", "item_type": "%s", "effect": "%s", "usable_in_exams": true, "max_charges": 1,
                 "applicable_challenge_scope": "%s", "multiplier": %s}
                """.formatted(account.student(), account.course(), order, SINGLE_CHARGE_ITEM, type, effect, scope,
                InventoryItemFixtures.factorFor(effect)));
        return itemOf(order);
    }

    /** Asks for a hold that must be rejected; returns the reason of its answer. */
    private String holdRejection(Fixture account, String amount) {
        String eventId = UUID.randomUUID().toString();
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account,
                holdCreate(account, UUID.randomUUID().toString(), amount), eventId);
        return jdbcTemplate.queryForObject("SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, '$.reason')) FROM outbox_events"
                + " WHERE event_type = 'HOLD_REJECTED' AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.correlation_id')) = ?",
                String.class, eventId);
    }

    /** Every answer of the goal, as type, reason and correlation. */
    private List<String> goalAnswers(String goal) {
        return jdbcTemplate.queryForList("SELECT CONCAT(event_type, ' ',"
                + " JSON_UNQUOTE(JSON_EXTRACT(payload, '$.reason')), ' ',"
                + " JSON_UNQUOTE(JSON_EXTRACT(payload, '$.correlation_id'))) FROM outbox_events"
                + " WHERE aggregate_id = ? ORDER BY id", String.class, goal);
    }

    private String contribute(Fixture account, String goal, String amount) {
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "order_type": "COLLECTIVE_PURCHASE",
                 "amount": %s, "ttl_seconds": 3600}
                """.formatted(account.student(), account.course(), goal, amount));
        return jdbcTemplate.queryForObject("SELECT id FROM coin_holds WHERE account_id = ? AND order_id = ?",
                String.class, account.id().toString(), goal);
    }

    private String charge(Fixture sender, String goal, String course, String total, String... holds) {
        String eventId = UUID.randomUUID().toString();
        String ids = "\"" + String.join("\", \"", holds) + "\"";
        dispatch(ACCOUNTING_EVENTS, "COLLECTIVE_PURCHASE_CONFIRM_REQUESTED", MARKET, sender, """
                {"order_id": "%s", "course_id": "%s", "expected_hold_ids": [%s], "expected_total_amount": %s,
                 "settlement": "GOAL_REACHED"}
                """.formatted(goal, course, ids, total), eventId);
        return eventId;
    }
}
