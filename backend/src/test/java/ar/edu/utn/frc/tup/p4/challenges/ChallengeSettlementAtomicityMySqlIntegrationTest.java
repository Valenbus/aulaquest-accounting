package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentUnenrolledEvent;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Forced failures and races of the settlement. The forced failures use the spies of the base
 * class, so one collaborator fails at an exact point; the races deliver real events from two
 * threads against the real database.
 * <p>A technical failure has to leave the event as if it had never arrived: besides the three
 * collaborators, the idempotency row rolls back too, otherwise the consumer's retry would be
 * discarded as a duplicate and the settlement would be lost. Each forced failure therefore
 * checks that row and then redelivers the same event without the failure.
 * <p>The failing collaborator does its real work first and fails afterwards, so what the test
 * shows is that the writes of the failing step roll back as well, not only those of the steps
 * that ran before it.
 * <p>That does not prove that the steps join the orchestrator's transaction. The failure is thrown inside the
 * collaborator, so a step that opened its own transaction ({@code REQUIRES_NEW}) would roll back too. That is
 * checked on its own by {@link #theThreeCollaboratorsRunInTheTransactionOfTheOrchestrator()}, which compares the
 * transaction that is active inside each one.
 */
@TestPropertySource(properties = {
        "app.accounts.lifecycle-enabled=true",
        // The real CoursesEventsListener starts with the flag above; no broker exists here and no test of this class
        // consumes from it, so its container is not started.
        "spring.kafka.listener.auto-startup=false"
})
class ChallengeSettlementAtomicityMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final long WAIT_SECONDS = 20;

    /**
     * INNODB_TRX is served from a cache that MySQL refreshes only when the last read is more than 0.1 s old:
     * polling faster keeps serving the first snapshot.
     */
    private static final long POLL_MILLIS = 150;

    private static final String ORCHESTRATOR = "the orchestrator";
    private static final String COINS_CREDIT = "coins credit";
    private static final String LIFE_HOLD_RESOLUTION = "life hold resolution";
    private static final String ITEM_RESOLUTION = "item resolution";

    /**
     * A thread stuck on a MySQL lock does not react to an interrupt until the lock wait times out
     * (innodb_lock_wait_timeout, 50 s by default): the wait for it to end must be longer than that.
     */
    private static final long LOCK_WAIT_SECONDS = 60;

    /**
     * Only scenario 41 needs it. The service exists with {@code app.accounts.lifecycle-enabled=true}, which this class
     * turns on (see its {@code @TestPropertySource}) and which also starts the real {@code CoursesEventsListener} and
     * the cohort archive recovery at startup. That is why the flag is not on in the base class: the other classes of
     * the flow do not need them.
     */
    @Autowired
    private AccountLifecycleService accountLifecycleService;

    /** Spy on the outbox, to fail right after the answer to Motor was appended. */
    @MockitoSpyBean
    private OutboxEventPort outboxSpy;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    // ---- forced failures -------------------------------------------------------------------

    // Scenario 37.
    @Test
    void aFailureInCoinsCreditDuringApprovedSettlementRevertsEverythingAndTheRetrySettles() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String payload = completed(account, attempt, "APPROVED", "50.00", item);
        doAnswer(doItAndThenFail()).when(coinsCreditSpy).applyChallengeCredit(any(), any(), any(), any());

        Map<String, Integer> before = outboxEventTypes(account);

        assertThrows(IllegalStateException.class, () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR,
                account, payload, eventId));

        // The credit was really written before it failed: nothing of it may survive.
        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals("RESERVED", itemStatus(item));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "0");
        assertFalse(isRegistered(eventId), "the idempotency row must roll back with the settlement");
        // The outbox rows of the failed attempt roll back too: nothing was published.
        assertPublished(account, before, Map.of());

        reset(coinsCreditSpy);
        assertRetrySettles(account, attempt, item, payload, eventId, before);
    }

    // Scenario 37.
    @Test
    void aFailureInLifeHoldResolutionDuringApprovedSettlementRevertsTheCoinsCreditTooAndTheRetrySettles()
            throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String payload = completed(account, attempt, "APPROVED", "50.00", item);
        // Stubbed behind the transactional proxy: through it, MANDATORY would run before the stub.
        LifeHoldTransactionService rawSpy = AopTestUtils.getUltimateTargetObject(lifeHoldSpy);
        doAnswer(doItAndThenFail()).when(rawSpy).resolveLifeHold(any(), any(), any(), any());

        Map<String, Integer> before = outboxEventTypes(account);

        assertThrows(IllegalStateException.class, () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR,
                account, payload, eventId));

        // The hold was really released before it failed: it must be PENDING again, with its life still reserved.
        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals("RESERVED", itemStatus(item));
        assertBalance(account, "0");
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertFalse(isRegistered(eventId), "the idempotency row must roll back with the settlement");
        // The outbox rows of the failed attempt roll back too: nothing was published.
        assertPublished(account, before, Map.of());

        reset(rawSpy);
        assertRetrySettles(account, attempt, item, payload, eventId, before);
    }

    // Scenario 37.
    @Test
    void aFailureInItemResolutionDuringApprovedSettlementRevertsCoinsAndLifeHoldTooAndTheRetrySettles()
            throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String payload = completed(account, attempt, "APPROVED", "50.00", item);
        doAnswer(doItAndThenFail()).when(inventorySpy).resolveReservedItemsForChallenge(any(), any(), any(), any(),
                any());

        Map<String, Integer> before = outboxEventTypes(account);

        assertThrows(IllegalStateException.class, () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR,
                account, payload, eventId));

        // It is the last step: it consumed the item for real, and that has to be undone along with the others.
        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals("RESERVED", itemStatus(item));
        assertBalance(account, "0");
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertFalse(isRegistered(eventId), "the idempotency row must roll back with the settlement");
        // The outbox rows of the failed attempt roll back too: nothing was published.
        assertPublished(account, before, Map.of());

        reset(inventorySpy);
        assertRetrySettles(account, attempt, item, payload, eventId, before);
    }

    // The answer to Motor is written in the transaction of the attempt: if a failure comes after it was
    // appended, it rolls back with everything else. With REQUIRES_NEW the row would survive.
    @Test
    void aFailureRightAfterLiquidationAppliedWasAppendedRevertsItWithTheRestAndTheRetrySettles() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String payload = completed(account, attempt, "APPROVED", "50.00", item);
        OutboxEventPort rawOutbox = AopTestUtils.getUltimateTargetObject(outboxSpy);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            OutboxMessage message = invocation.getArgument(0);
            if ("LIQUIDATION_APPLIED".equals(message.getEventType())) {
                throw new IllegalStateException("forced failure");
            }
            return null;
        }).when(rawOutbox).append(any());

        Map<String, Integer> before = outboxEventTypes(account);

        assertThrows(IllegalStateException.class, () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR,
                account, payload, eventId));

        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals("RESERVED", itemStatus(item));
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertFalse(isRegistered(eventId), "the idempotency row must roll back with the settlement");
        // The LIQUIDATION_APPLIED row was really written before the failure: nothing of it may survive.
        assertPublished(account, before, Map.of());

        reset(rawOutbox);
        assertRetrySettles(account, attempt, item, payload, eventId, before);
    }

    // Scenario 37.
    @Test
    void aFailureInItemResolutionDuringDisapprovedSettlementRevertsTheLifeDebitAndTheRetrySettles()
            throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String payload = completed(account, attempt, "DISAPPROVE", "0", item);
        doAnswer(doItAndThenFail()).when(inventorySpy).resolveReservedItemsForChallenge(any(), any(), any(), any(),
                any());

        Map<String, Integer> before = outboxEventTypes(account);

        assertThrows(IllegalStateException.class, () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR,
                account, payload, eventId));

        // The life was already debited when the items failed: the debit and the ledger entry must roll back.
        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals(0, intColumn(account, "total_lives_lost"));
        assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("RESERVED", itemStatus(item));
        assertFalse(isRegistered(eventId), "the idempotency row must roll back with the settlement");
        assertEquals(0, settlementRows(account, attempt), "the row of the closure must roll back with the attempt");
        // The outbox rows of the failed attempt roll back too: nothing was published.
        assertPublished(account, before, Map.of());

        reset(inventorySpy);
        deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);

        assertEquals("COMMITTED", holdStatus(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertEquals(1, intColumn(account, "total_lives_lost"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("CONSUMED", itemStatus(item));
        assertTrue(isRegistered(eventId), "the retry registers the event once it is applied");
        assertEquals("COMPLETED", settlementClosureType(account, attempt));
        assertPublished(account, before, Map.of("LIFE_DEBITED", 1, "ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    /**
     * Records the JPA resource holder bound to the current transaction at four points of one approved settlement:
     * the orchestrator itself and each of the three collaborators. A step that joins the orchestrator's transaction
     * sees the same holder; one that opens its own ({@code REQUIRES_NEW}) gets a new one, and the message names it.
     * <p>The orchestrator is recorded through {@code findReservedShields}, which it calls right before the steps. That
     * method has no {@code @Transactional} of its own, so it runs in the transaction the orchestrator opened and the
     * holder it sees is the orchestrator's. The collaborators are stubbed behind their transactional proxy, so what
     * is recorded is what the proxy set up for the real method.
     */
    @Test
    void theThreeCollaboratorsRunInTheTransactionOfTheOrchestrator() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String payload = completed(account, attempt, "APPROVED", "50.00", item);
        CoinsCreditService rawCoins = AopTestUtils.getUltimateTargetObject(coinsCreditSpy);
        LifeHoldTransactionService rawLifeHold = AopTestUtils.getUltimateTargetObject(lifeHoldSpy);
        InventoryItemService rawInventory = AopTestUtils.getUltimateTargetObject(inventorySpy);
        Map<String, Object> holders = new LinkedHashMap<>();
        doAnswer(recordingTransaction(holders, ORCHESTRATOR)).when(rawInventory)
                .findReservedShields(any(), any(), any());
        doAnswer(recordingTransaction(holders, COINS_CREDIT)).when(rawCoins)
                .applyChallengeCredit(any(), any(), any(), any());
        doAnswer(recordingTransaction(holders, LIFE_HOLD_RESOLUTION)).when(rawLifeHold)
                .resolveLifeHold(any(), any(), any(), any());
        doAnswer(recordingTransaction(holders, ITEM_RESOLUTION)).when(rawInventory)
                .resolveReservedItemsForChallenge(any(), any(), any(), any(), any());
        try {
            deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);
        } finally {
            reset(rawCoins, rawLifeHold, rawInventory);
        }

        assertEquals(Set.of(ORCHESTRATOR, COINS_CREDIT, LIFE_HOLD_RESOLUTION, ITEM_RESOLUTION), holders.keySet(),
                "the orchestrator and each collaborator must have been called");
        Object orchestrator = holders.get(ORCHESTRATOR);
        assertNotNull(orchestrator, "the orchestrator must run inside a transaction");
        assertSame(orchestrator, holders.get(COINS_CREDIT), "coins credit must join the orchestrator's transaction");
        assertSame(orchestrator, holders.get(LIFE_HOLD_RESOLUTION),
                "life hold resolution must join the orchestrator's transaction");
        assertSame(orchestrator, holders.get(ITEM_RESOLUTION),
                "item resolution must join the orchestrator's transaction");
    }

    private Answer<Object> recordingTransaction(Map<String, Object> holders, String step) {
        return invocation -> {
            holders.put(step, TransactionSynchronizationManager.isActualTransactionActive()
                    ? TransactionSynchronizationManager.getResource(entityManagerFactory) : null);
            return invocation.callRealMethod();
        };
    }

    /** The collaborator does its real work and then fails, so its own writes have to roll back as well. */
    private static Answer<Object> doItAndThenFail() {
        return invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("forced failure");
        };
    }

    /**
     * Redelivers the event that failed, as the consumer's retry does, now that the failure is gone: it must be
     * processed as new, settle everything, leave its idempotency row and publish exactly what the settlement
     * publishes, as if the failed attempt had never happened.
     */
    private void assertRetrySettles(Fixture account, String attempt, UUID item, String payload, String eventId,
                                    Map<String, Integer> before) {
        assertEquals(0, settlementRows(account, attempt), "the row of the closure must roll back with the attempt");

        deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CHALLENGE_APPROVED", holdReleaseReason(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "50.00");
        assertEquals("CONSUMED", itemStatus(item));
        assertTrue(isRegistered(eventId), "the retry registers the event once it is applied");
        assertEquals("COMPLETED", settlementClosureType(account, attempt));
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    // ---- races -----------------------------------------------------------------------------

    @Test
    void theSameEventDeliveredTwiceAtTheSameTimeIsAppliedOnce() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String payload = completed(account, attempt, "APPROVED", "50.00", item);

        Map<String, Integer> before = outboxEventTypes(account);

        runTogether(
                () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId),
                () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId));

        // Whichever thread registered the eventId first applied it; the other one found it already taken.
        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "50.00");
        assertEquals("CONSUMED", itemStatus(item));
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    @Test
    void twoAttemptsOfTheSameAccountSettledAtTheSameTimeAreBothApplied() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String first = UUID.randomUUID().toString();
        String second = UUID.randomUUID().toString();
        reserve(account, first).andExpect(status().isCreated());
        reserve(account, second).andExpect(status().isCreated());
        String firstEvent = trackEvent(UUID.randomUUID().toString());
        String secondEvent = trackEvent(UUID.randomUUID().toString());
        String firstPayload = completed(account, first, "APPROVED", "50.00", null);
        String secondPayload = completed(account, second, "APPROVED", "50.00", null);

        Map<String, Integer> before = outboxEventTypes(account);

        runTogether(
                () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, firstPayload, firstEvent),
                () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, secondPayload,
                        secondEvent));

        // Both lock the same account row, "account first" like every module: one waits for the other, never a deadlock.
        assertEquals("RELEASED", holdStatus(account, first));
        assertEquals("RELEASED", holdStatus(account, second));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(2, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "100.00");
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 2, "LIQUIDATION_APPLIED", 2));
    }

    /**
     * Two closures of the same attempt with different eventIds, forced to interleave: the first one stops inside the
     * coins credit, with the account locked and its row of challenge_settlements written but not committed, until the
     * second one is waiting for the account lock in InnoDB. The second one took its snapshot before that commit, so
     * only a current read of the registry (the duplicate insert and the FOR SHARE read) can see the first closure.
     */
    @Test
    void twoClosuresOfTheSameAttemptWithDifferentEventIdsApplyOnceAndRejectTheOther() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        // Tracked before the threads start: the tracker is not thread-safe, so the threads only deliver.
        String first = trackEvent(UUID.randomUUID().toString());
        String second = trackEvent(UUID.randomUUID().toString());
        String payload = completed(account, attempt, "APPROVED", "50.00", item);
        CountDownLatch firstHoldsTheLock = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        doAnswer(invocation -> {
            Object credited = invocation.callRealMethod();
            firstHoldsTheLock.countDown();
            assertTrue(releaseFirst.await(WAIT_SECONDS, TimeUnit.SECONDS), "the first closure was never released");
            return credited;
        }).when(coinsCreditSpy).applyChallengeCredit(any(), any(), any(), any());

        Map<String, Integer> before = outboxEventTypes(account);

        ExecutorService executor = Executors.newFixedThreadPool(2, TestOrganizations.TEST_ORGANIZATION_THREADS);
        try {
            Future<?> one = executor.submit(
                    () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, first));
            assertTrue(firstHoldsTheLock.await(WAIT_SECONDS, TimeUnit.SECONDS), "the first closure never got inside");
            Future<?> two = executor.submit(
                    () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, second));
            awaitAccountLockWait(two);
            releaseFirst.countDown();
            one.get(WAIT_SECONDS, TimeUnit.SECONDS);
            two.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            // Nothing is asserted here: it would replace the failure that brought the test to this point.
            releaseFirst.countDown();
            executor.shutdownNow();
            executor.awaitTermination(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
            reset(coinsCreditSpy);
        }

        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertBalance(account, "50.00");
        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CONSUMED", itemStatus(item));
        assertEquals(1, settlementRows(account, attempt));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertTrue(isRegistered(first), "the first closure was applied");
        assertTrue(isRegistered(second), "the rejection registers the second eventId");
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "ITEM_CONSUMED", 1,
                "LIQUIDATION_APPLIED", 1, "LIQUIDATION_REJECTED", 1));
    }

    // Scenario 41.
    @Test
    void deactivationAndLiquidationOnTheSameAccountRunInParallelWithoutDeadlock() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String enrollmentId = jdbcTemplate.queryForObject("SELECT enrollment_id FROM student_accounts WHERE id = ?",
                String.class, account.id().toString());
        AccountKey key = new AccountKey(account.student(), account.course());
        // Tracked before the threads start: the tracker is not thread-safe, so the threads only deliver.
        String liquidationEvent = trackEvent(UUID.randomUUID().toString());
        String unenrollEventId = trackEvent(UUID.randomUUID().toString());
        String payload = completed(account, attempt, "APPROVED", "50.00", item);

        // Both threads lock the same single row, "account first" like every module: whichever
        // gets there first, the other waits for its commit and then proceeds — never a deadlock.
        runTogether(
                () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, liquidationEvent),
                () -> accountLifecycleService.unenroll(new StudentUnenrolledEvent(unenrollEventId,
                        "STUDENT_UNENROLLED", key, enrollmentId, COURSES, Instant.now())));

        assertEquals(Boolean.FALSE, jdbcTemplate.queryForObject("SELECT is_active FROM student_accounts WHERE id = ?",
                Boolean.class, account.id().toString()));
        // Whichever operation won the race, the hold ends up RELEASED either way — deactivation
        // releases any still-PENDING hold itself. The reason tells which one actually happened.
        assertEquals("RELEASED", holdStatus(account, attempt));
        if (ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT") == 1) {
            assertEquals("CHALLENGE_APPROVED", holdReleaseReason(account, attempt));
        } else {
            assertEquals("ACCOUNT_DEACTIVATED", holdReleaseReason(account, attempt));
            assertEquals("ACCOUNT_INACTIVE", rejectionReason(account, attempt));
        }
    }

    /**
     * Runs two tasks at the same time and fails if either one fails or hangs: a deadlock shows up as a timeout.
     * Both threads announce they are ready and wait for one signal, so neither starts ahead of the other. That
     * removes the head start of the first one, but it cannot force how the two interleave inside the database.
     * <p>Nothing is asserted in the {@code finally}: that would replace the failure that brought the test there with
     * a bare "expected true", and the cause would be lost. The {@code finally} only waits, long enough for a thread
     * stuck on a lock to end its transaction before the cleanup deletes the rows it holds. On success both threads
     * have already ended when it runs, so there is nothing left to check.
     */
    private static void runTogether(Runnable first, Runnable second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2, TestOrganizations.TEST_ORGANIZATION_THREADS);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<?> one = executor.submit(() -> startTogether(ready, go, first));
            Future<?> two = executor.submit(() -> startTogether(ready, go, second));
            assertTrue(ready.await(WAIT_SECONDS, TimeUnit.SECONDS), "both threads must be ready to start");
            go.countDown();
            one.get(WAIT_SECONDS, TimeUnit.SECONDS);
            two.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private static void startTogether(CountDownLatch ready, CountDownLatch go, Runnable task) {
        ready.countDown();
        try {
            go.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted before the signal to start", e);
        }
        task.run();
    }

    /**
     * Polls InnoDB until a transaction is in LOCK WAIT on student_accounts: the second closure, blocked on the
     * account lock that the first one holds. It waits for a condition, with a limit, never for a fixed time. The
     * application user has no PROCESS privilege, so it reads INNODB_TRX as root, which the Testcontainers MySQL image
     * creates with the same password (as LifeHoldLockOrderMySqlIntegrationTest does).
     */
    private void awaitAccountLockWait(Future<?> waiter) throws Exception {
        HikariDataSource pool = jdbcTemplate.getDataSource().unwrap(HikariDataSource.class);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        try (Connection root = DriverManager.getConnection(pool.getJdbcUrl(), "root", pool.getPassword());
             PreparedStatement query = root.prepareStatement("SELECT COUNT(*) FROM information_schema.INNODB_TRX"
                     + " WHERE trx_state = 'LOCK WAIT' AND trx_query LIKE '%student_accounts%'")) {
            while (System.nanoTime() < deadline) {
                if (waiter.isDone()) {
                    fail("the second closure finished without waiting for the account lock");
                }
                try (ResultSet waiting = query.executeQuery()) {
                    waiting.next();
                    if (waiting.getInt(1) > 0) {
                        return;
                    }
                }
                TimeUnit.MILLISECONDS.sleep(POLL_MILLIS);
            }
        }
        fail("the second closure never waited for the account lock");
    }
}
