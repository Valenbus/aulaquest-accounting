package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentEnrolledEvent;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentUnenrolledEvent;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationStatus;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CourseAuthorizationPort;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * G12-HU84: the whole life cycle of a student against real MySQL 8, with every piece real:
 * the enrollment of Persona 1 (STUDENT_ENROLLED through {@link AccountLifecycleService}) with
 * the PAR-12 of the cohort as Courses answers it (mocked), Motor's reservation over HTTP, the settlement and the
 * recovery on challenges.events, Market's purchase on market.events, the lives history over
 * HTTP and the lives reconciliation. Only Courses (the authorization of the account queries,
 * which the lives history does not use) is a double: its real adapter does not exist yet.
 * <p>It also covers the cases of the detailed plan of Persona 3 that nothing else covered: a
 * redelivered recovery (C.26), two recoveries at the same time (C.27), a purchase racing a
 * recovery (I.88) and the history of an account that was deactivated (G.65).
 * <p>Enrollment needs {@code app.accounts.lifecycle-enabled}, which also starts the real
 * {@code CoursesEventsListener}; there is no broker here, so its container is not started, as
 * in {@code ChallengeSettlementAtomicityMySqlIntegrationTest}. These properties give the class
 * its own Spring context.
 */
@TestPropertySource(properties = {
        "app.accounts.lifecycle-enabled=true",
        "spring.kafka.listener.auto-startup=false",
        "app.lives.purchase.enabled=true",
        "app.lives.reconciliation.enabled=true",
        "app.lives.history.enabled=true",
        "app.accounts.queries-enabled=true"
})
class LivesCycleEndToEndMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String ADMIN = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String OWN_HISTORY = "/api/accounting/courses/{courseId}/accounts/me/lives-movements";
    private static final String ADMIN_HISTORY =
            "/api/accounting/courses/{courseId}/accounts/{studentId}/lives-movements";
    /** PAR-12 of every test: an account opens with 2 lives and can hold up to 3. */
    private static final int PAR12_INITIAL = 2;
    private static final int PAR12_MAX = 3;
    /** A thread stuck on a MySQL lock only ends when innodb_lock_wait_timeout (50 s) expires. */
    private static final long WAIT_SECONDS = 60;

    @Autowired
    private AccountLifecycleService accountLifecycleService;

    @Autowired
    private LivesReconciliationService reconciliation;

    @Autowired
    private MeterRegistry meterRegistry;

    /** Courses, for the account queries that bring the identity; the lives history never asks it. */
    @MockitoBean
    private CourseAuthorizationPort courses;

    private final List<UUID> enrolledAccounts = new ArrayList<>();

    @BeforeEach
    void coursesAnswersTheCohortLives() {
        // Runs after the base class stub (3/3): this cohort has its own PAR-12 in Courses.
        CohortLivesStub.answer(lifeParameters, PAR12_INITIAL, PAR12_MAX);
    }

    /** Runs before the base class cleanup: the enrolled accounts are not created through its fixture. */
    @AfterEach
    void deleteEnrolledAccounts() {
        // Fixture-only DELETEs: the application never deletes accounts nor PAR-12.
        for (UUID account : enrolledAccounts) {
            deleteDomainData(account);
            jdbcTemplate.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        enrolledAccounts.clear();
    }

    // ---- the whole cycle (HU84 T01, T02 and T03) -------------------------------------------

    @Test
    void aStudentLosesEveryLifeRecoversOneBuysUpToTheMaximumAndTheLedgerExplainsIt() throws Exception {
        // 1. Enrollment: the account opens with the lives of PAR-12, and the ledger says why.
        Fixture account = enroll();
        assertEquals(PAR12_INITIAL, intColumn(account, "current_lives"));
        assertEquals(0, intColumn(account, "total_lives_lost"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "INITIAL_CREDIT"));
        // The account did not exist before, so everything in its outbox is what the enrollment published.
        assertEquals(Map.of("LIFE_CREDITED", 1), outboxEventTypes(account), "events the enrollment published");

        // 2. and 3. Every failed attempt reserves a life and then spends it.
        for (int lost = 1; lost <= PAR12_INITIAL; lost++) {
            String attempt = UUID.randomUUID().toString();
            reserve(account, attempt).andExpect(status().isCreated());
            assertEquals(1, intColumn(account, "reserved_lives"), "the reservation holds one life");
            Map<String, Integer> before = outboxEventTypes(account);

            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "DISAPPROVE", "0", null));

            assertEquals("COMMITTED", holdStatus(account, attempt));
            assertEquals(0, intColumn(account, "reserved_lives"));
            assertEquals(PAR12_INITIAL - lost, intColumn(account, "current_lives"));
            assertEquals(lost, intColumn(account, "total_lives_lost"));
            assertEquals(lost, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
            assertPublished(account, before, Map.of("LIFE_DEBITED", 1, "LIQUIDATION_APPLIED", 1));
        }

        // 4. With no lives left there is nothing to put at stake: Motor's reservation is refused.
        reserve(account, UUID.randomUUID().toString())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("INSUFFICIENT_LIVES"));
        assertEquals(PAR12_INITIAL, holdCount(account), "the refused reservation leaves no hold");

        // 5. The recovery challenge gives exactly one life back, without a reservation.
        Map<String, Integer> beforeRecovery = outboxEventTypes(account);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, UUID.randomUUID().toString(), "APPROVED"));
        assertEquals(1, intColumn(account, "current_lives"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT"));
        assertEquals(PAR12_INITIAL, intColumn(account, "total_lives_lost"), "a credit never lowers the losses");
        assertEquals(0, intColumn(account, "reserved_lives"), "the recovery reserves nothing");
        assertEquals(PAR12_INITIAL, holdCount(account), "no new hold: only the two of the failed attempts");
        assertPublished(account, beforeRecovery, Map.of("LIFE_CREDITED", 1, "LIQUIDATION_APPLIED", 1));

        // 6. A purchase above the maximum is truncated: it records the delta really credited.
        Map<String, Integer> beforePurchase = outboxEventTypes(account);
        String orderId = UUID.randomUUID().toString();
        buyLives(account, orderId, 5);
        assertEquals(PAR12_MAX, intColumn(account, "current_lives"), "truncated at the maximum of PAR-12");
        assertEquals(PAR12_MAX - 1, purchasedQuantity(orderId), "the ledger records +2, not the 5 bought");
        assertEquals(PAR12_INITIAL, intColumn(account, "total_lives_lost"));
        assertPublished(account, beforePurchase, Map.of("LIFE_CREDITED", 1));

        // 7. The student's own history explains every life, and the reconciliation finds no discrepancy.
        Map<String, Integer> history = ownHistoryByMovementType(account);
        assertEquals(Map.of("INITIAL_CREDIT", 1, "CHALLENGE_DEDUCT", PAR12_INITIAL,
                "CHALLENGE_RECOVERY_CREDIT", 1, "LIFE_PURCHASE_CREDIT", 1), history);
        assertEquals(LivesReconciliationStatus.CONSISTENT, reconciliation.reconcileAccount(account.id()).status());
        assertBalance(account, "0");
    }

    // ---- recovery: redelivery and race (C.26 and C.27) -------------------------------------

    @Test
    void aRedeliveredRecoveryGivesBackOnlyOneLife() throws Exception {
        Fixture account = accountWithNoLivesLeft();
        String eventId = UUID.randomUUID().toString();
        String payload = completedRecovery(account, UUID.randomUUID().toString(), "APPROVED");

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);

        assertEquals(1, intColumn(account, "current_lives"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT"));
        assertTrue(isRegistered(eventId));
        assertEquals(LivesReconciliationStatus.CONSISTENT, reconciliation.reconcileAccount(account.id()).status());
    }

    // ---- recovery: the credit is one life capped at the maximum of PAR-12 -------------------

    @Test
    void anApprovedRecoveryWithOneLifeLeftGivesTheSecondLife() throws Exception {
        Fixture account = enroll();
        String failed = UUID.randomUUID().toString();
        reserve(account, failed).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, failed, "DISAPPROVE", "0", null));
        assertEquals(PAR12_INITIAL - 1, intColumn(account, "current_lives"));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, UUID.randomUUID().toString(), "APPROVED"));

        assertEquals(PAR12_INITIAL, intColumn(account, "current_lives"), "one life more, below the maximum");
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT"));
        assertPublished(account, before, Map.of("LIFE_CREDITED", 1, "LIQUIDATION_APPLIED", 1));
        assertEquals(LivesReconciliationStatus.CONSISTENT, reconciliation.reconcileAccount(account.id()).status());
    }

    @Test
    void anApprovedRecoveryAtTheMaximumLeavesNoEntryAndIsAudited() throws Exception {
        Fixture account = enroll();
        buyLives(account, UUID.randomUUID().toString(), PAR12_MAX);
        assertEquals(PAR12_MAX, intColumn(account, "current_lives"));
        String attempt = UUID.randomUUID().toString();
        String eventId = UUID.randomUUID().toString();
        int entriesBefore = ledgerRows("lives_ledgers", account);
        Map<String, Integer> before = outboxEventTypes(account);
        double recoveredBefore = recoveredCount();

        List<String> atMaximum;
        List<String> credited;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completedRecovery(account, attempt, "APPROVED"), eventId);
            atMaximum = audit.lines("LIFE_RECOVERY_AT_MAXIMUM");
            credited = audit.lines("LIFE_RECOVERY_CREDITED");
        }

        assertEquals(PAR12_MAX, intColumn(account, "current_lives"), "the lives do not change");
        assertEquals(entriesBefore, ledgerRows("lives_ledgers", account), "no entry in the ledger");
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT"));
        assertPublished(account, before, Map.of("LIQUIDATION_APPLIED", 1));
        assertEquals(1, atMaximum.size(), "one line, written with the commit of the attempt");
        assertTrue(credited.isEmpty(), "nothing was credited");
        Map<String, String> fields = AuditLogCapture.fields(atMaximum.get(0));
        assertEquals(attempt, fields.get("reference"));
        assertEquals(account.id().toString(), fields.get("accountId"));
        assertEquals(String.valueOf(PAR12_MAX), fields.get("currentLives"));
        assertEquals(String.valueOf(PAR12_MAX), fields.get("maxLives"));
        assertEquals("COMPLETED", settlementClosureType(account, attempt));
        assertEquals(1, settlementRows(account, attempt));
        assertTrue(isRegistered(eventId));
        assertEquals(recoveredBefore + 1, recoveredCount(), "it counts as a recovery, not as a failure");
        assertEquals(LivesReconciliationStatus.CONSISTENT, reconciliation.reconcileAccount(account.id()).status());
    }

    // ---- recovery: a second closure of the same attempt, with another eventId (challenge_settlements) ----

    // The registry of closures rejects it, whatever the lives of the account are.
    @Test
    void aSecondRecoveryOfTheSameAttemptIsRejectedAsAlreadySettled() throws Exception {
        Fixture account = accountWithNoLivesLeft();
        String attempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, attempt, "APPROVED"));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, attempt, "APPROVED"));

        assertEquals(1, intColumn(account, "current_lives"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT"));
        assertEquals("COMPLETED", settlementClosureType(account, attempt));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
        assertEquals(LivesReconciliationStatus.CONSISTENT, reconciliation.reconcileAccount(account.id()).status());
    }

    // Before the registry only currentLives == 0 protected the recovery: a replay after losing the life again
    // gave a second life for the same attempt.
    @Test
    void aReplayedRecoveryAfterLosingTheLifeAgainDoesNotGiveASecondLife() throws Exception {
        Fixture account = accountWithNoLivesLeft();
        String recovery = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, recovery, "APPROVED"));
        // The student loses the recovered life in a failed attempt, so the account is back at zero lives.
        String failed = UUID.randomUUID().toString();
        reserve(account, failed).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, failed, "DISAPPROVE", "0", null));
        assertEquals(0, intColumn(account, "current_lives"));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, recovery, "APPROVED"));

        assertEquals(0, intColumn(account, "current_lives"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT"));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, recovery));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
        assertEquals(LivesReconciliationStatus.CONSISTENT, reconciliation.reconcileAccount(account.id()).status());
    }

    // The first closure is the one that counts: a corrected result has to come as a new attempt.
    @Test
    void anApprovedRecoveryAfterADisapprovedOneOfTheSameAttemptIsRejectedAsAlreadySettled() throws Exception {
        Fixture account = accountWithNoLivesLeft();
        String attempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, attempt, "DISAPPROVE"));
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completedRecovery(account, attempt, "APPROVED"));

        assertEquals(0, intColumn(account, "current_lives"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT"));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1));
    }

    @Test
    void twoRecoveriesOfDifferentAttemptsAtTheSameTimeEachGiveALifeUpToTheMaximum() throws Exception {
        Fixture account = accountWithNoLivesLeft();
        // Tracked before the threads start: the tracker is not thread-safe, so the threads only deliver.
        String first = trackEvent(UUID.randomUUID().toString());
        String second = trackEvent(UUID.randomUUID().toString());

        List<Throwable> failures = runTogether(
                () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                        completedRecovery(account, UUID.randomUUID().toString(), "APPROVED"), first),
                () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                        completedRecovery(account, UUID.randomUUID().toString(), "APPROVED"), second));

        // They are two different attempts: the rule of the zero lives is Roadmap's, not Accounting's.
        assertNull(failures.get(0));
        assertNull(failures.get(1));
        int expected = Math.min(2, PAR12_MAX);
        assertEquals(expected, intColumn(account, "current_lives"), "one life per attempt, up to the maximum");
        assertEquals(expected, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT"));
        assertTrue(isRegistered(first));
        assertTrue(isRegistered(second));
        assertEquals(LivesReconciliationStatus.CONSISTENT, reconciliation.reconcileAccount(account.id()).status());
    }

    // ---- a purchase racing a recovery (I.88) -----------------------------------------------

    @Test
    void aPurchaseAndARecoveryAtTheSameTimeNeverFailAndKeepTheMaximum() throws Exception {
        Fixture account = accountWithNoLivesLeft();
        String recoveryEvent = trackEvent(UUID.randomUUID().toString());
        String purchaseEvent = trackEvent(UUID.randomUUID().toString());
        String orderId = UUID.randomUUID().toString();

        List<Throwable> failures;
        List<String> atMaximum;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            failures = runTogether(
                    () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                            completedRecovery(account, UUID.randomUUID().toString(), "APPROVED"), recoveryEvent),
                    () -> deliver(MARKET_EVENTS, "LIFE_PURCHASE_CONFIRMED", MARKET, account,
                            purchasePayload(account, orderId, 5), purchaseEvent));
            atMaximum = audit.lines("LIFE_RECOVERY_AT_MAXIMUM");
        }

        assertNull(failures.get(0), "the recovery never fails: it credits or finds the maximum");
        assertNull(failures.get(1), "the purchase never fails: it truncates");
        assertEquals(PAR12_MAX, intColumn(account, "current_lives"), "whatever the order, the maximum");
        assertTrue(isRegistered(recoveryEvent));
        if (ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT") == 1) {
            // The recovery went first, from 0 lives; the purchase credited what was left up to the maximum.
            assertEquals(PAR12_MAX - 1, purchasedQuantity(orderId));
            assertTrue(atMaximum.isEmpty());
        } else {
            // The purchase went first up to the maximum: the recovery credited nothing and was audited.
            assertEquals(PAR12_MAX, purchasedQuantity(orderId));
            assertEquals(1, atMaximum.size());
        }
        assertEquals(PAR12_INITIAL, intColumn(account, "total_lives_lost"));
        assertEquals(LivesReconciliationStatus.CONSISTENT, reconciliation.reconcileAccount(account.id()).status());
    }

    // ---- history of a deactivated account (G.65) -------------------------------------------

    @Test
    void aDeactivatedAccountKeepsItsLivesHistory() throws Exception {
        Fixture account = enroll();
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));

        String unenrollEvent = trackEvent(UUID.randomUUID().toString());
        accountLifecycleService.unenroll(new StudentUnenrolledEvent(unenrollEvent, "STUDENT_UNENROLLED",
                new AccountKey(account.student(), account.course()), enrollmentIdOf(account), COURSES,
                Instant.now()));

        assertFalse(jdbcTemplate.queryForObject("SELECT is_active FROM student_accounts WHERE id = ?",
                Boolean.class, account.id().toString()));
        // The deactivation is a logical deletion: the lives and the losses stay, and so does every movement.
        assertEquals(PAR12_INITIAL - 1, intColumn(account, "current_lives"));
        assertEquals(1, intColumn(account, "total_lives_lost"));
        mvc.perform(get(ADMIN_HISTORY, account.course(), account.student())
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", ADMIN)
                        .header("X-User-Roles", "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(2));
    }

    // ---- steps and reads -------------------------------------------------------------------

    /**
     * Enrolls a new student the way Courses does (STUDENT_ENROLLED), so the account opens with the
     * INITIAL_CREDIT of PAR-12. The enrollment event is tracked so its idempotency row is cleaned up.
     */
    private Fixture enroll() {
        AccountKey key = new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String eventId = trackEvent(UUID.randomUUID().toString());
        accountLifecycleService.enroll(new StudentEnrolledEvent(eventId, "STUDENT_ENROLLED", key,
                UUID.randomUUID().toString(), COURSES, "ROSTER_VALIDATED", Instant.now()));
        UUID id = UUID.fromString(jdbcTemplate.queryForObject(
                "SELECT id FROM student_accounts WHERE student_id = ? AND course_cohort_id = ?", String.class,
                key.studentId(), key.courseCohortId()));
        enrolledAccounts.add(id);
        return new Fixture(id, key.studentId(), key.courseCohortId());
    }

    /** An enrolled student who already lost every life of PAR-12 in failed attempts. */
    private Fixture accountWithNoLivesLeft() throws Exception {
        Fixture account = enroll();
        for (int lost = 0; lost < PAR12_INITIAL; lost++) {
            String attempt = UUID.randomUUID().toString();
            reserve(account, attempt).andExpect(status().isCreated());
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "DISAPPROVE", "0", null));
        }
        assertEquals(0, intColumn(account, "current_lives"));
        return account;
    }

    /** Market confirms a purchase of lives on market.events, as its LIFE_PURCHASE_CONFIRMED. */
    private void buyLives(Fixture account, String orderId, int quantity) {
        dispatch(MARKET_EVENTS, "LIFE_PURCHASE_CONFIRMED", MARKET, account, purchasePayload(account, orderId,
                quantity));
    }

    private static String purchasePayload(Fixture account, String orderId, int quantity) {
        return """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "quantity": %d}
                """.formatted(account.student(), account.course(), orderId, quantity);
    }

    /** The quantity of the LIFE_PURCHASE_CREDIT of an order: what was really credited. */
    private int purchasedQuantity(String orderId) {
        return jdbcTemplate.queryForObject("SELECT quantity FROM lives_ledgers WHERE movement_type = "
                + "'LIFE_PURCHASE_CREDIT' AND source_reference_id = ?", Integer.class, orderId);
    }

    private String enrollmentIdOf(Fixture account) {
        return jdbcTemplate.queryForObject("SELECT enrollment_id FROM student_accounts WHERE id = ?", String.class,
                account.id().toString());
    }

    /** The student's own lives history (/me) over HTTP, counted by movement type. */
    private Map<String, Integer> ownHistoryByMovementType(Fixture account) throws Exception {
        String body = mvc.perform(get(OWN_HISTORY, account.course()).param("size", "100")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", account.student())
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Map<String, Integer> byType = new HashMap<>();
        for (JsonNode movement : mapper.readTree(body).get("content")) {
            byType.merge(movement.get("movement_type").asText(), 1, Integer::sum);
        }
        return byType;
    }

    /**
     * Runs two deliveries at the same time and returns what each one threw, or null when it ended
     * well. Both threads wait for one signal, so neither starts ahead of the other; that removes
     * the head start, but it cannot force how they interleave inside the database.
     */
    private static List<Throwable> runTogether(Runnable first, Runnable second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Throwable>> results = new ArrayList<>();
            for (Runnable task : List.of(first, second)) {
                results.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        task.run();
                        return null;
                    } catch (RuntimeException failure) {
                        return failure;
                    }
                }));
            }
            if (!ready.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                fail("the two threads did not start");
            }
            go.countDown();
            List<Throwable> failures = new ArrayList<>();
            for (Future<Throwable> result : results) {
                failures.add(result.get(WAIT_SECONDS, TimeUnit.SECONDS));
            }
            return failures;
        } finally {
            pool.shutdown();
            // Long enough for a thread stuck on a lock to end its transaction before the cleanup runs.
            pool.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    /** How many closures counted as a recovery so far (the counter does not exist until the first one). */
    private double recoveredCount() {
        Counter counter = meterRegistry.find("accounting.challenges.liquidation").tag("result", "recovered")
                .tag("reason", "none").counter();
        return counter == null ? 0 : counter.count();
    }
}
