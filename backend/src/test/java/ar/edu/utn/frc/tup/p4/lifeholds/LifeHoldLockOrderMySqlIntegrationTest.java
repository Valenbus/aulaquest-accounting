package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountLifeReservationsPort;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeResolution;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Two life hold operations on the same account, against real MySQL 8. Each
 * test forces the interleaving: the first transaction finishes its work and
 * keeps its locks; the second one starts and InnoDB holds it in LOCK WAIT;
 * then the first one commits. What this proves is that the second one waits,
 * reads again after the lock and sees the result of the first one. It does not
 * prove the lock order nor the absence of deadlocks: the first one never
 * waits, so no cycle can form whatever the order is. The deactivation does
 * what AccountLifecycleServiceImpl.unenroll does for the life holds (release
 * them and mark the account inactive), but without the coin holds and the
 * inventory of AccountDeactivationResourcesImpl.
 */
@TestPropertySource(properties = {"app.lifeholds.enabled=true", "app.lives.writer.enabled=true"})
class LifeHoldLockOrderMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final long WAIT_SECONDS = 30L;
    private static final long POLL_MILLIS = 150L;

    @Autowired
    private LifeHoldTransactionService service;

    @Autowired
    private AccountLifeReservationsPort deactivation;

    @Autowired
    private AccountAccessService accounts;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcTemplate jdbc;

    /** Same mocks as LifeHoldServicesMySqlIntegrationTest, so both share one Spring context. */
    @MockitoBean
    private InventoryItemService inventory;

    @MockitoSpyBean
    private LivesLedgerWriteService livesLedger;

    private final List<UUID> createdAccounts = new ArrayList<>();

    /** Fixture-only DELETE: the application never deletes holds nor accounts. */
    @AfterEach
    void deleteCreatedData() {
        for (UUID account : createdAccounts) {
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_type = 'LIFE_HOLD' AND aggregate_id IN"
                    + " (SELECT id FROM life_holds WHERE account_id = ?)", account.toString());
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_id = ?", account.toString());
            LedgerCleanup.delete(jdbc, "DELETE FROM lives_ledgers WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM life_holds WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        createdAccounts.clear();
    }

    @Test
    void aDeactivationWaitsForTheLiquidationAndFindsNothingLeftToRelease() throws Exception {
        UUID account = account();
        LifeHoldEntity hold = openHold(account, "chl-1");

        Outcome<Void> deactivated = race(
                () -> service.resolveLifeHold("evt-1", account, "chl-1", LifeResolution.CHALLENGE_FAILED),
                Work.of(() -> deactivate(account)));

        deactivated.assertSucceeded();
        assertEquals("COMMITTED", status(hold));
        assertEquals(2, intColumn("current_lives", account));
        assertEquals(0, intColumn("reserved_lives", account));
        assertEquals(1, intColumn("total_lives_lost", account));
        assertEquals(0, releasedEvents(hold));
    }

    @Test
    void aLiquidationWaitsForTheDeactivationAndIsRejectedAsInactiveAccount() throws Exception {
        UUID account = account();
        LifeHoldEntity hold = openHold(account, "chl-1");

        Outcome<LifeHoldEntity> resolved = race(
                () -> deactivate(account),
                () -> service.resolveLifeHold("evt-1", account, "chl-1", LifeResolution.CHALLENGE_FAILED));

        resolved.assertFailedWith(AccountInactiveException.class);
        assertEquals("RELEASED", status(hold));
        assertEquals("ACCOUNT_DEACTIVATED", releaseReason(hold));
        assertEquals(3, intColumn("current_lives", account));
        assertEquals(0, intColumn("reserved_lives", account));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ?",
                Integer.class, account.toString()));
    }

    @Test
    void aLiquidationWaitsForTheAbortAndIsRejectedAsInvalidState() throws Exception {
        UUID account = account();
        LifeHoldEntity hold = openHold(account, "chl-1");

        Outcome<LifeHoldEntity> resolved = race(
                () -> service.releaseForChallengeCancellation(account, "chl-1"),
                () -> service.resolveLifeHold("evt-1", account, "chl-1", LifeResolution.CHALLENGE_APPROVED));

        resolved.assertFailedWith(LifeHoldInvalidStateException.class);
        assertEquals("CHALLENGE_ABORTED", releaseReason(hold));
        assertEquals(0, intColumn("reserved_lives", account));
        assertEquals(3, intColumn("current_lives", account));
    }

    @Test
    void anAbortWaitsForTheLiquidationAndIsRejectedAsInvalidState() throws Exception {
        UUID account = account();
        LifeHoldEntity hold = openHold(account, "chl-1");

        Outcome<LifeHoldEntity> released = race(
                () -> service.resolveLifeHold("evt-1", account, "chl-1", LifeResolution.CHALLENGE_APPROVED),
                () -> service.releaseForChallengeCancellation(account, "chl-1"));

        released.assertFailedWith(LifeHoldInvalidStateException.class);
        assertEquals("CHALLENGE_APPROVED", releaseReason(hold));
        assertEquals(0, intColumn("reserved_lives", account));
        assertEquals(0, releasedEvents(hold));
    }

    @Test
    void aDeactivationWaitsForTheAbortAndFindsNothingLeftToRelease() throws Exception {
        UUID account = account();
        LifeHoldEntity hold = openHold(account, "chl-1");

        Outcome<Void> deactivated = race(
                () -> service.releaseForChallengeCancellation(account, "chl-1"),
                Work.of(() -> deactivate(account)));

        deactivated.assertSucceeded();
        assertEquals("RELEASED", status(hold));
        assertEquals("CHALLENGE_ABORTED", releaseReason(hold));
        assertEquals(3, intColumn("current_lives", account));
        assertEquals(0, intColumn("reserved_lives", account));
        assertEquals(1, releasedEvents(hold));
        assertEquals(0, livesLedgerRows(account));
    }

    // Holds of two attempts: only the account lock orders them. Without it
    // the abort would rewrite reserved_lives from a stale read (lost update).
    @Test
    void anAbortWaitsForAReservationOfAnotherAttemptAndKeepsItsReservedLife() throws Exception {
        UUID account = account();
        LifeHoldEntity aborted = openHold(account, "chl-1");

        Outcome<LifeHoldEntity> released = race(
                () -> service.createLifeHold(accounts.lockById(account), "chl-2"),
                () -> service.releaseForChallengeCancellation(account, "chl-1"));

        released.assertSucceeded();
        assertEquals("CHALLENGE_ABORTED", releaseReason(aborted));
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM life_holds WHERE account_id = ?"
                + " AND challenge_id = 'chl-2'", String.class, account.toString()));
        assertEquals(1, intColumn("reserved_lives", account));
        assertEquals(3, intColumn("current_lives", account));
    }

    // The service does not check that the account is active: the hold that
    // the deactivation already released is what rejects the abort.
    @Test
    void anAbortWaitsForTheDeactivationAndFindsTheHoldAlreadyReleased() throws Exception {
        UUID account = account();
        LifeHoldEntity hold = openHold(account, "chl-1");

        Outcome<LifeHoldEntity> released = race(
                () -> deactivate(account),
                () -> service.releaseForChallengeCancellation(account, "chl-1"));

        released.assertFailedWith(LifeHoldInvalidStateException.class);
        assertEquals("RELEASED", status(hold));
        assertEquals("ACCOUNT_DEACTIVATED", releaseReason(hold));
        assertEquals(3, intColumn("current_lives", account));
        assertEquals(0, intColumn("reserved_lives", account));
        assertEquals(0, livesLedgerRows(account));
    }

    /**
     * Runs first in a transaction that keeps its locks until second is
     * waiting on them in InnoDB, then commits it and lets second finish.
     * @param first operation that wins the account lock
     * @param second operation that has to wait for it
     * @return how second ended
     */
    private <T> Outcome<T> race(Runnable first, Work<T> second) throws Exception {
        CountDownLatch firstHoldsLocks = new CountDownLatch(1);
        CountDownLatch commitFirst = new CountDownLatch(1);
        AtomicReference<Throwable> firstFailure = new AtomicReference<>();
        ExecutorService workers = Executors.newFixedThreadPool(2, TestOrganizations.TEST_ORGANIZATION_THREADS);
        try {
            Future<?> winner = workers.submit(() -> transaction.executeWithoutResult(status -> {
                try {
                    first.run();
                } catch (RuntimeException | Error failed) {
                    firstFailure.set(failed);
                    throw failed;
                } finally {
                    firstHoldsLocks.countDown();
                }
                await(commitFirst);
            }));
            assertTrue(firstHoldsLocks.await(WAIT_SECONDS, TimeUnit.SECONDS), "first never took its locks");
            if (firstFailure.get() != null) {
                throw new AssertionError("the first transaction failed", firstFailure.get());
            }
            AtomicLong waiterConnection = new AtomicLong();
            Future<T> waiter = workers.submit(() -> transaction.execute(status -> {
                waiterConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                return second.run();
            }));
            awaitLockWait(waiter, waiterConnection);
            commitFirst.countDown();
            winner.get(WAIT_SECONDS, TimeUnit.SECONDS);
            return Outcome.of(waiter);
        } finally {
            commitFirst.countDown();
            // Nothing is asserted here: it would replace the failure that brought the test to this point.
            workers.shutdownNow();
            workers.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    /**
     * Polls InnoDB until the waiter's own connection is in LOCK WAIT, so a
     * transaction left waiting by another test class cannot satisfy it. The
     * application user has no PROCESS privilege, so it reads INNODB_TRX as
     * root, which the Testcontainers MySQL image creates with the same password.
     * INNODB_TRX is served from a cache that MySQL refreshes only when the last
     * read is more than 0.1 s old: polling faster keeps serving the first snapshot.
     */
    private void awaitLockWait(Future<?> waiter, AtomicLong waiterConnection) throws Exception {
        HikariDataSource pool = jdbc.getDataSource().unwrap(HikariDataSource.class);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        try (Connection root = DriverManager.getConnection(pool.getJdbcUrl(), "root", pool.getPassword());
             PreparedStatement query = root.prepareStatement("SELECT COUNT(*) FROM information_schema.INNODB_TRX"
                     + " WHERE trx_state = 'LOCK WAIT' AND trx_mysql_thread_id = ?")) {
            while (System.nanoTime() < deadline) {
                if (waiter.isDone()) {
                    fail("second finished without waiting for the account lock: " + Outcome.of(waiter));
                }
                query.setLong(1, waiterConnection.get());
                try (ResultSet waiting = query.executeQuery()) {
                    waiting.next();
                    if (waiting.getInt(1) > 0) {
                        return;
                    }
                }
                TimeUnit.MILLISECONDS.sleep(POLL_MILLIS);
            }
        }
        fail("second never waited for the account lock");
    }

    private void deactivate(UUID account) {
        StudentAccount locked = accounts.lockById(account);
        deactivation.releaseForDeactivation(locked, AccountDeactivationContext.archived());
        locked.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.now());
        accounts.saveLocked(locked);
    }

    private LifeHoldEntity openHold(UUID account, String challengeId) {
        return transaction.execute(status ->
                service.createLifeHold(accounts.lockById(account), challengeId));
    }

    private UUID account() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id, current_lives,"
                        + " is_active, created_user, last_updated_user) VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', "
                            + "?, ?, ?, 3, true, ?, ?)",
                id.toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), USER, USER);
        createdAccounts.add(id);
        return id;
    }

    private String status(LifeHoldEntity hold) {
        return jdbc.queryForObject("SELECT status FROM life_holds WHERE id = ?", String.class,
                hold.getId().toString());
    }

    private String releaseReason(LifeHoldEntity hold) {
        return jdbc.queryForObject("SELECT release_reason FROM life_holds WHERE id = ?", String.class,
                hold.getId().toString());
    }

    private int intColumn(String column, UUID account) {
        return jdbc.queryForObject("SELECT " + column + " FROM student_accounts WHERE id = ?", Integer.class,
                account.toString());
    }

    private int releasedEvents(LifeHoldEntity hold) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?"
                + " AND event_type = 'LIFE_HOLD_RELEASED'", Integer.class, hold.getId().toString());
    }

    private int livesLedgerRows(UUID account) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ?", Integer.class,
                account.toString());
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the test never let the first transaction commit");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    /** Operation run by the waiting transaction. */
    @FunctionalInterface
    private interface Work<T> {
        T run();

        /**
         * Adapts an operation without a result.
         * @param action operation to run
         * @return the operation, returning null
         */
        static Work<Void> of(Runnable action) {
            return () -> {
                action.run();
                return null;
            };
        }
    }

    /** How the waiting transaction ended: its value or its failure. */
    private record Outcome<T>(T value, Throwable failure) {

        static <T> Outcome<T> of(Future<T> future) throws InterruptedException, TimeoutException {
            try {
                return new Outcome<>(future.get(WAIT_SECONDS, TimeUnit.SECONDS), null);
            } catch (ExecutionException failed) {
                return new Outcome<>(null, failed.getCause());
            }
        }

        void assertSucceeded() {
            if (failure != null) {
                throw new AssertionError("the waiting transaction failed", failure);
            }
        }

        void assertFailedWith(Class<? extends Throwable> expected) {
            assertInstanceOf(expected, failure, "the waiting transaction should have been rejected");
        }

        @Override
        public T value() {
            assertSucceeded();
            return value;
        }
    }
}
