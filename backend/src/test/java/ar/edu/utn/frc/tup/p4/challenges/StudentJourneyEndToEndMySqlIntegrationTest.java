package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationStatus;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
import ar.edu.utn.frc.tup.p4.support.AccountInvariants;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * E2E-01 of docs/test-plans/99: the whole cycle of one student, entered only through the borders of the
 * service and checked through them, with the invariants and both reconciliations at the end.
 * <p>Step 11 of the plan also lists {@code items-movements}: that route is not in develop yet (it comes with
 * feature/items-ledger), so this scenario reads the item through {@code me/items} instead.
 */
class StudentJourneyEndToEndMySqlIntegrationTest extends AbstractAccountingEndToEndTest {

    private static final String ORG = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final int PAR12_INITIAL = 3;
    private static final int PAR12_MAX = 5;

    @Autowired
    private BalanceReconciliationService coinsReconciliation;

    @Autowired
    private LivesReconciliationService livesReconciliation;

    @Test
    void aStudentEarnsBuysEquipsIsProtectedLosesIsRectifiedAndReversedAndEveryViewExplainsIt() throws Exception {
        CohortLivesStub.answer(lifeParameters, PAR12_INITIAL, PAR12_MAX);

        // 1. Enrollment: the lives of the PAR-12 of the cohort.
        Fixture student = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        AccountInvariants.Snapshot start = AccountInvariants.snapshot(jdbcTemplate, student.id());
        assertState(student, "0", "0", PAR12_INITIAL, 0, 0);
        assertEquals(Map.of("LIFE_CREDITED", 1), outboxEventTypes(student));

        // 2. An approved attempt without a life at stake credits its coins.
        Map<String, Integer> before = outboxEventTypes(student);
        String earned = UUID.randomUUID().toString();
        reserve(student, earned, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, student,
                completed(student, earned, "APPROVED", "100.00", null));
        assertPublished(student, before, Map.of("BALANCE_CREDITED", 1, "LIQUIDATION_APPLIED", 1));
        assertState(student, "100", "0", PAR12_INITIAL, 0, 0);

        // 3. Market reserves the price of a shield.
        String order = UUID.randomUUID().toString();
        before = outboxEventTypes(student);
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, student, holdCreate(student, order, "40.00"));
        assertPublished(student, before, Map.of("HOLD_CREATED", 1));
        assertState(student, "100", "40", PAR12_INITIAL, 0, 0);

        // 4. Market confirms the purchase and the item it bought.
        before = outboxEventTypes(student);
        dispatch(ACCOUNTING_EVENTS, "HOLD_CONFIRM_REQUESTED", MARKET, student,
                "{\"hold_id\": \"" + holdOf(order) + "\"}");
        dispatch(MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, student, shieldConfirmed(student, order, 2));
        assertPublished(student, before, Map.of("HOLD_CONFIRMED", 1, "BALANCE_DEBITED", 1, "ITEM_CREDITED", 1));
        assertState(student, "60", "0", PAR12_INITIAL, 0, 0);
        UUID shield = itemOf(order);

        // 5. The student equips it over HTTP: allowed, because the hold of its order is COMMITTED.
        mvc.perform(asStudent(put(API + "/courses/{c}/accounts/me/items/equipped", student.course()), student.student(),
                        ORG).contentType(MediaType.APPLICATION_JSON)
                        .content(equipBody(shield)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rejected").isEmpty());
        mvc.perform(asStudent(get(API + "/courses/{c}/accounts/me/items", student.course()), student.student(), ORG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.item_instance_id == '%s')].status", shield).value("EQUIPPED"));

        // 6. Motor reserves a life and the equipped shield.
        String protectedAttempt = UUID.randomUUID().toString();
        reserve(student, protectedAttempt).andExpect(status().isCreated());
        assertEquals("RESERVED", itemStatus(shield));
        assertState(student, "60", "0", PAR12_INITIAL, 1, 0);

        // 7. Disapproved with the shield listed: the shield absorbs it, the life stays.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, student,
                completed(student, protectedAttempt, "DISAPPROVE", "0", shield));
        assertAll(
                () -> assertEquals("SHIELD_APPLIED", holdReleaseReason(student, protectedAttempt)),
                () -> assertEquals("EQUIPPED", itemStatus(shield)),
                () -> assertEquals(1, remainingUses(shield)));
        assertState(student, "60", "0", PAR12_INITIAL, 0, 0);

        // 8. Disapproved without a shield: the life is lost.
        String lostAttempt = UUID.randomUUID().toString();
        reserve(student, lostAttempt).andExpect(status().isCreated());
        before = outboxEventTypes(student);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, student,
                completed(student, lostAttempt, "DISAPPROVE", "0", null));
        assertPublished(student, before, Map.of("LIFE_DEBITED", 1, "LIQUIDATION_APPLIED", 1));
        assertEquals(false, outboxPayload(student, "LIFE_DEBITED").path("never_lost_a_life").asBoolean(true));
        assertState(student, "60", "0", PAR12_INITIAL - 1, 0, 1);

        // 9. The professor rectifies the grade: the coins of the attempt and the lost life come back.
        before = outboxEventTypes(student);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, student,
                rectification(student, lostAttempt, 2, "APPROVED", "30.00"));
        JsonNode adjusted = outboxPayload(student, "LIQUIDATION_ADJUSTED");
        assertAll(
                () -> assertEquals(0, adjusted.path("coins_delta").decimalValue().compareTo(new BigDecimal("30"))),
                () -> assertEquals(1, adjusted.path("life_delta").asInt()));
        assertState(student, "90", "0", PAR12_INITIAL, 0, 0);

        // 10. The professor reverses the attempt: the net it left is undone.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, student,
                reversalOf(completed(student, lostAttempt, "DISAPPROVE", "0", null)));
        assertTrue(outboxEventTypes(student).containsKey("LIQUIDATION_REVERSED"));
        assertState(student, "60", "0", PAR12_INITIAL, 0, 0);

        // 11. Every view tells the same story.
        assertEquals(Map.of("CHALLENGE_CREDIT", 1, "DIRECT_PURCHASE_DEBIT", 1, "CHALLENGE_ADJUSTMENT_CREDIT", 1,
                "COINS_REVERSAL", 1), movementTypes(asStudent(get(API
                + "/courses/{c}/accounts/me/coins-movements", student.course()), student.student(), ORG)));
        assertEquals(Map.of("INITIAL_CREDIT", 1, "CHALLENGE_DEDUCT", 1, "CHALLENGE_LOSS_ADJUSTMENT_CREDIT", 1),
                movementTypes(asStudent(get(API + "/courses/{c}/accounts/me/lives-movements", student.course()),
                        student.student(), ORG)));
        mvc.perform(asReadingService(get(API + "/courses/{c}/accounts", student.course()), ORG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].student_id").value(student.student()))
                .andExpect(jsonPath("$.content[0].total_lives_lost").value(0))
                .andExpect(jsonPath("$.content[0].never_lost_a_life").value(true));
        mvc.perform(asProfessor(get(API + "/courses/{c}/economy/summary", student.course()), ORG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.coins.earned").value(100.0))
                .andExpect(jsonPath("$.coins.spent").value(40.0))
                .andExpect(jsonPath("$.coins.in_circulation").value(60.0))
                .andExpect(jsonPath("$.coins.reserved").value(0.0))
                .andExpect(jsonPath("$.lives.lost_total").value(0));
        Set<String> actions = auditActions(student);
        assertTrue(actions.containsAll(Set.of("LIQUIDATION_APPLIED", "ITEMS_EQUIPMENT_UPDATED",
                "CHALLENGE_RESULT_ADJUSTED", "LIQUIDATION_REVERSED")), "audit trail: " + actions);

        // 12. Both reconciliations agree with the ledgers, and so do the invariants.
        assertTrue(coinsReconciliation.reconcileAccount(student.id()).isConsistent());
        assertEquals(LivesReconciliationStatus.CONSISTENT, livesReconciliation.reconcileAccount(student.id()).status());
        AccountInvariants.assertHoldSince(jdbcTemplate, start);
    }

    // ---- helpers ---------------------------------------------------------------------------

    /** What the student reads in GET me, which is what the account row holds. */
    private void assertState(Fixture student, String total, String reserved, int lives, int reservedLives,
                             int livesLost) throws Exception {
        BigDecimal available = new BigDecimal(total).subtract(new BigDecimal(reserved));
        mvc.perform(asStudent(get(API + "/courses/{c}/accounts/me", student.course()), student.student(), ORG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_balance").value(Double.parseDouble(total)))
                .andExpect(jsonPath("$.reserved_balance").value(Double.parseDouble(reserved)))
                .andExpect(jsonPath("$.available_balance").value(available.doubleValue()))
                .andExpect(jsonPath("$.current_lives").value(lives))
                .andExpect(jsonPath("$.max_lives").value(PAR12_MAX))
                .andExpect(jsonPath("$.reserved_lives").value(reservedLives))
                .andExpect(jsonPath("$.total_lives_lost").value(livesLost));
    }

    private Map<String, Integer> movementTypes(
            MockHttpServletRequestBuilder request) throws Exception {
        String body = mvc.perform(request.param("size", "100")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Map<String, Integer> byType = new HashMap<>();
        for (JsonNode movement : mapper.readTree(body).get("content")) {
            byType.merge(movement.get("movement_type").asText(), 1, Integer::sum);
        }
        return byType;
    }

    private Set<String> auditActions(Fixture student) throws Exception {
        String body = mvc.perform(asAdmin(get(API + "/courses/{c}/accounts/{s}/audit-trail", student.course(),
                        student.student()), ORG).param("size", "100"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Set<String> actions = new HashSet<>();
        mapper.readTree(body).get("content").forEach(entry -> actions.add(entry.get("action").asText()));
        return actions;
    }

}
