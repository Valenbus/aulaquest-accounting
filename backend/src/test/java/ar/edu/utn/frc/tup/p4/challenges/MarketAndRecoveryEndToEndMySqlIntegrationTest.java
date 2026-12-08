package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentEnrolledEvent;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldExpirationScheduler;
import ar.edu.utn.frc.tup.p4.support.AccountInvariants;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The scenarios of docs/test-plans/99 that cross several flows and were still missing: an auction and a collective
 * goal watched from the economy (E2E-04), the way back of a student without lives (E2E-05) and what Courses being
 * down leaves behind once it returns (E2E-07).
 * <p>E2E-07 covers Courses here. Its other two parts already have their tests: a broker that fails during the relay
 * in {@code OutboxRelayTest} ({@code aTransportFailureStopsTheBatch}, {@code pendingRowIsRetriedWithTheSameEventId})
 * and a lock that times out in {@code ChallengeReservationConcurrencyMySqlIntegrationTest}.
 */
class MarketAndRecoveryEndToEndMySqlIntegrationTest extends AbstractAccountingEndToEndTest {

    private static final String ORG = TestOrganizations.TEST_ORGANIZATION_ID;

    @Autowired
    private CoinHoldExpirationScheduler expiration;

    // E2E-04: the auction.
    @Test
    void anAuctionMovesTheReservationsAndOnlyTheWinnerPays() throws Exception {
        String course = UUID.randomUUID().toString();
        Fixture winner = richStudent(course, "100.00");
        Fixture loser = richStudent(course, "100.00");
        Fixture late = richStudent(course, "100.00");
        Fixture poor = richStudent(course, "30.00");
        String order = UUID.randomUUID().toString();
        String winnerBid = bid(winner, order, "20.00");
        String loserBid = bid(loser, order, "25.00");
        String lateBid = bid(late, order, "10.00");
        String poorBid = bid(poor, order, "20.00");

        increase(winner, winnerBid, "60.00");
        increase(poor, poorBid, "31.00");
        assertEquals("INSUFFICIENT_BALANCE", outboxPayload(poor, "HOLD_REJECTED").path("reason").asText(),
                "the delta of 11 is covered by the 10 left");
        assertAmount("115.00", economy(course).path("reserved"), "60 + 25 + 10 + 20");
        assertAmount("0", economy(course).path("spent"), "a reservation is not spent");

        dispatch(ACCOUNTING_EVENTS, "HOLD_CONFIRM_REQUESTED", MARKET, winner,
                "{\"hold_id\": \"" + winnerBid + "\"}");
        dispatch(ACCOUNTING_EVENTS, "HOLD_RELEASE_REQUESTED", MARKET, loser,
                "{\"hold_id\": \"" + loserBid + "\", \"release_reason\": \"AUCTION_LOST\"}");
        dispatch(ACCOUNTING_EVENTS, "HOLD_RELEASE_REQUESTED", MARKET, poor,
                "{\"hold_id\": \"" + poorBid + "\", \"release_reason\": \"AUCTION_CANCELLED\"}");
        // Market never names this bidder: its bid ends by time.
        jdbcTemplate.update("UPDATE coin_holds SET expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)), lateBid);
        expiration.expireDueHolds();

        assertAll(
                () -> assertBalance(winner, "40.00"),
                () -> assertBalance(loser, "100.00"),
                () -> assertEquals(1, ledgerCount("coins_ledgers", winner, "AUCTION_WIN_DEBIT")),
                () -> assertEquals("TTL_EXPIRED", releaseReason(lateBid)),
                () -> assertNull(outboxPayload(late, "HOLD_EXPIRED").path("correlation_id").textValue()),
                () -> assertAmount("60.00", economy(course).path("spent"), "only the winner"),
                () -> assertAmount("0", economy(course).path("reserved"), "nothing is left reserved"));
    }

    // E2E-04: the collective goal.
    @Test
    void aGoalIsExtendedChargedOnceAndAskingAgainChargesNothing() throws Exception {
        String course = UUID.randomUUID().toString();
        Fixture[] students = new Fixture[4];
        String[] holds = new String[4];
        String goal = UUID.randomUUID().toString();
        for (int index = 0; index < students.length; index++) {
            students[index] = richStudent(course, "100.00");
            dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, students[index], """
                    {"student_id": "%s", "course_id": "%s", "order_id": "%s", "order_type": "COLLECTIVE_PURCHASE",
                     "amount": 10.00, "ttl_seconds": 3600}
                    """.formatted(students[index].student(), course, goal));
            holds[index] = jdbcTemplate.queryForObject("SELECT id FROM coin_holds WHERE account_id = ?",
                    String.class, students[index].id().toString());
        }
        Instant extended = Instant.now().plus(Duration.ofDays(2)).truncatedTo(ChronoUnit.SECONDS);
        dispatch(ACCOUNTING_EVENTS, "HOLD_EXPIRY_EXTEND_REQUESTED", MARKET, students[0], """
                {"order_id": "%s", "course_id": "%s", "new_expires_at": "%s"}
                """.formatted(goal, course, extended));
        assertEquals(4, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM coin_holds WHERE order_id = ?"
                + " AND expires_at = ?", Integer.class, goal, Timestamp.from(extended)));
        assertAmount("40.00", economy(course).path("reserved"), "the four contributions");
        String batch = """
                {"order_id": "%s", "course_id": "%s", "expected_hold_ids": ["%s"], "expected_total_amount": 40.00,
                 "settlement": "GOAL_REACHED"}
                """.formatted(goal, course, String.join("\", \"", holds));

        dispatch(ACCOUNTING_EVENTS, "COLLECTIVE_PURCHASE_CONFIRM_REQUESTED", MARKET, students[0], batch);
        dispatch(ACCOUNTING_EVENTS, "COLLECTIVE_PURCHASE_CONFIRM_REQUESTED", MARKET, students[0], batch);

        for (Fixture student : students) {
            assertBalance(student, "90.00");
            assertEquals(1, ledgerCount("coins_ledgers", student, "COLLECTIVE_PURCHASE_DEBIT"), "charged once");
        }
        assertEquals(2, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?"
                + " AND event_type = 'COLLECTIVE_PURCHASE_CONFIRMED'", Integer.class, goal), "both are answered");
        assertAmount("40.00", economy(course).path("spent"), "the second batch moved nothing");
        assertAmount("0", economy(course).path("reserved"), "nothing is left reserved");
    }

    // E2E-05
    @Test
    void aStudentWithoutLivesRecoversBuysUpToTheMaximumAndCorrectionsFollow() throws Exception {
        CohortLivesStub.answer(lifeParameters, 2, 3);
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        AccountInvariants.Snapshot start = AccountInvariants.snapshot(jdbcTemplate, account.id());
        for (int lost = 0; lost < 2; lost++) {
            String attempt = UUID.randomUUID().toString();
            reserve(account, attempt).andExpect(status().isCreated());
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "DISAPPROVE", "0", null));
        }

        // No lives: nothing can be put at stake.
        reserve(account, UUID.randomUUID().toString())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("INSUFFICIENT_LIVES"));

        // A recovery gives one, and the gate of Roadmap sees it.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, UUID.randomUUID().toString(), "APPROVED"));
        mvc.perform(asReadingService(get(API + "/courses/{c}/accounts/{s}/lives-availability", account.course(),
                        account.student()), ORG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current_lives").value(1));

        // A purchase of 10 credits only up to the maximum.
        purchase(account, 10);
        assertEquals(3, intColumn(account, "current_lives"));

        // Another recovery at the maximum leaves no entry and wins no life (#478): its rectification
        // takes none.
        String atMaximum = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, atMaximum, "APPROVED"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT"), "no second entry");
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, atMaximum, 2, "DISAPPROVE", "0"));
        assertEquals(3, intColumn(account, "current_lives"));

        // And the reversal of a recovery that left no entry has nothing to reverse: it takes no life.
        String reversed = UUID.randomUUID().toString();
        String closure = completedRecovery(account, reversed, "APPROVED");
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));

        assertAll(
                () -> assertEquals(3, intColumn(account, "current_lives")),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "LIFE_REVERSAL")),
                () -> assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE"
                        + " partition_key = ? AND event_type = 'LIQUIDATION_REVERSAL_REJECTED'"
                        + " AND payload LIKE '%NOTHING_TO_REVERSE%'", Integer.class, account.partitionKey())));
        AccountInvariants.assertHoldSince(jdbcTemplate, start);
    }

    // E2E-07: what was refused while Courses was down is applied once when it is delivered again.
    @Test
    void whatFailedWhileCoursesWasDownIsAppliedOnceWhenItIsDeliveredAgain() throws Exception {
        String student = UUID.randomUUID().toString();
        String course = UUID.randomUUID().toString();
        StudentEnrolledEvent enrollment = new StudentEnrolledEvent(trackEvent(UUID.randomUUID().toString()),
                "STUDENT_ENROLLED", new AccountKey(student, course), UUID.randomUUID().toString(), COURSES,
                "ROSTER_VALIDATED", Instant.now());
        when(lifeParameters.freshForCohort(anyString())).thenThrow(new LifeParametersUnavailableException());

        assertThrows(LifeParametersUnavailableException.class, () -> accountLifecycle.enroll(enrollment));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM student_accounts WHERE student_id = ?",
                Integer.class, student), "no account without its initial lives");

        // Courses is back: the same event opens the account, once.
        reset(lifeParameters);
        CohortLivesStub.answer(lifeParameters, 1, 3);
        accountLifecycle.enroll(enrollment);
        Fixture account = opened(student, course);
        assertEquals(1, ledgerCount("lives_ledgers", account, "INITIAL_CREDIT"));

        // The same for a purchase.
        String eventId = UUID.randomUUID().toString();
        String purchase = """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "quantity": 1}
                """.formatted(student, course, UUID.randomUUID());
        when(lifeParameters.prefetched(anyString())).thenThrow(new LifeParametersUnavailableException());
        assertThrows(LifeParametersUnavailableException.class,
                () -> dispatch(MARKET_EVENTS, "LIFE_PURCHASE_CONFIRMED", MARKET, account, purchase, eventId));
        assertEquals(1, intColumn(account, "current_lives"), "nothing credited");

        reset(lifeParameters);
        CohortLivesStub.answer(lifeParameters, 1, 3);
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(MARKET_EVENTS, "LIFE_PURCHASE_CONFIRMED", MARKET, account, purchase, eventId);
            dispatch(MARKET_EVENTS, "LIFE_PURCHASE_CONFIRMED", MARKET, account, purchase, eventId);
            // The event id stops the repeat; the guard of the order, the second defense, never gets to see it.
            assertEquals(0, audit.lines("LIFE_PURCHASE_DUPLICATE_ORDER").size());
        }

        // From 1 of 3: a second credit would show as 3, the maximum does not hide it.
        assertEquals(2, intColumn(account, "current_lives"), "credited once");
        assertEquals(1, ledgerCount("lives_ledgers", account, "LIFE_PURCHASE_CREDIT"));
        assertTrue(isRegistered(eventId));
    }

    // ---- helpers ---------------------------------------------------------------------------

    private Fixture richStudent(String course, String coins) {
        Fixture student = enroll(ORG, UUID.randomUUID().toString(), course);
        credit(student, coins);
        return student;
    }

    private String bid(Fixture student, String order, String amount) {
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, student, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "order_type": "AUCTION_BID",
                 "amount": %s, "ttl_seconds": 1800}
                """.formatted(student.student(), student.course(), order, amount));
        return jdbcTemplate.queryForObject("SELECT id FROM coin_holds WHERE account_id = ? AND order_id = ?",
                String.class, student.id().toString(), order);
    }

    private void increase(Fixture student, String hold, String total) {
        dispatch(ACCOUNTING_EVENTS, "HOLD_INCREASE_REQUESTED", MARKET, student,
                "{\"hold_id\": \"" + hold + "\", \"new_total_amount\": " + total + "}");
    }

    private void purchase(Fixture account, int quantity) {
        dispatch(MARKET_EVENTS, "LIFE_PURCHASE_CONFIRMED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "quantity": %d}
                """.formatted(account.student(), account.course(), UUID.randomUUID(), quantity));
    }

    private String releaseReason(String hold) {
        return jdbcTemplate.queryForObject("SELECT release_reason FROM coin_holds WHERE id = ?", String.class, hold);
    }

    private JsonNode economy(String course) throws Exception {
        return mapper.readTree(mvc.perform(asProfessor(get(API + "/courses/{c}/economy/summary", course), ORG))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("coins");
    }

    private static void assertAmount(String expected, JsonNode actual, String what) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()), what + ": " + actual);
    }
}
