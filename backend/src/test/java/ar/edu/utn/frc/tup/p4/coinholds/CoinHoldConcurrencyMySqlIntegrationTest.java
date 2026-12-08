package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.coinholds.ConcurrentHoldCommands.Call;
import ar.edu.utn.frc.tup.p4.coinholds.ConcurrentHoldCommands.Run;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldExpirationRun;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Coin holds under contention, against real MySQL (HU135 T03). Many commands at once on one
 * account, on one hold and on one collective goal. No timing assertions: only replies, rows and
 * balances count. The invariants are the ones of CLAUDE.md: reservedBalance is the sum of the
 * PENDING holds, a hold ends in one terminal state, and nothing is debited twice.
 */
class CoinHoldConcurrencyMySqlIntegrationTest extends AbstractCoinHoldLoadMySqlTest {

    private static final int SAME_ACCOUNT_COMMANDS = 24;
    private static final String HOLD_AMOUNT = "10.00";
    /** Room for half of the commands only. */
    private static final String TIGHT_BALANCE = "120.00";
    private static final int CONTESTED_HOLDS = 8;
    private static final int GOAL_CONTRIBUTIONS = 10;
    private static final int ROUNDS = 5;
    private static final long WAIT_SECONDS = 30;

    @Autowired
    private DataSource dataSource;

    @Test
    @DisplayName("muchos holds a la vez en una cuenta nunca reservan mas que el saldo")
    void manyCreatesOnOneAccountNeverReserveMoreThanTheBalance() throws Exception {
        Account account = account(TIGHT_BALANCE);
        List<Call> calls = new ArrayList<>();
        for (int i = 0; i < SAME_ACCOUNT_COMMANDS; i++) {
            calls.add(() -> create(account, UUID.randomUUID().toString(), HoldOrderType.DIRECT_PURCHASE,
                    HOLD_AMOUNT));
        }

        Run run = ConcurrentHoldCommands.fire(calls);

        assertTrue(run.errors().isEmpty(), "no technical failure: " + run.errors());
        long created = run.answered().stream().filter(id -> "HOLD_CREATED".equals(replyTo(id))).count();
        List<String> rejections = run.answered().stream().map(this::rejectionReason)
                .filter(reason -> reason != null).toList();
        assertEquals(SAME_ACCOUNT_COMMANDS, created + rejections.size(), "every command got one reply");
        assertTrue(rejections.stream().allMatch("INSUFFICIENT_BALANCE"::equals), rejections.toString());
        assertEquals(12, created, "exactly what the balance allows, never more");
        assertEquals(0, amount(TIGHT_BALANCE).compareTo(balance(account, "reserved_balance")));
        assertEquals(0, amount(TIGHT_BALANCE).compareTo(balance(account, "total_balance")), "nothing debited");
        assertReservedMatchesPending(account);
    }

    @Test
    @DisplayName("confirmar y liberar el mismo hold a la vez termina en un solo estado y un solo debito")
    void confirmAndReleaseOfTheSameHoldEndInOneStateAndAtMostOneDebit() throws Exception {
        Account account = account("1000.00");
        List<UUID> contested = new ArrayList<>();
        List<Call> calls = new ArrayList<>();
        for (int i = 0; i < CONTESTED_HOLDS; i++) {
            UUID hold = createdHold(account, HoldOrderType.DIRECT_PURCHASE, HOLD_AMOUNT);
            contested.add(hold);
            calls.add(() -> confirm(hold));
            calls.add(() -> release(hold, "PURCHASE_NOT_COMPLETED"));
        }

        Run run = ConcurrentHoldCommands.fire(calls);

        assertTrue(run.errors().isEmpty(), "no technical failure: " + run.errors());
        int committed = 0;
        for (UUID hold : contested) {
            String status = holdStatus(hold);
            assertTrue("COMMITTED".equals(status) || "RELEASED".equals(status), status);
            committed += "COMMITTED".equals(status) ? 1 : 0;
            assertEquals("COMMITTED".equals(status) ? 1 : 0, count("SELECT COUNT(*) FROM coins_ledgers "
                    + "WHERE account_id = ? AND source_reference_id = (SELECT order_id FROM coin_holds WHERE id = ?)",
                    account.id().toString(), hold.toString()), "one debit only for a confirmed hold");
        }
        long rejected = run.answered().stream().map(this::rejectionReason).filter("INVALID_HOLD_STATE"::equals)
                .count();
        assertEquals(CONTESTED_HOLDS, rejected, "the loser of each pair is told the hold already moved");
        BigDecimal debited = amount(HOLD_AMOUNT).multiply(BigDecimal.valueOf(committed));
        assertEquals(0, amount("1000.00").subtract(debited).compareTo(balance(account, "total_balance")));
        assertEquals(0, BigDecimal.ZERO.compareTo(balance(account, "reserved_balance")));
        assertReservedMatchesPending(account);
    }

    @Test
    @DisplayName("una liberacion y el job de vencimiento sobre el mismo hold vencido lo liberan una sola vez")
    void releaseAndTheExpirationJobReleaseADueHoldOnlyOnce() throws Exception {
        Account account = account("1000.00");
        Instant due = Instant.now().minusSeconds(60);
        List<UUID> dueHolds = new ArrayList<>();
        List<Call> calls = new ArrayList<>();
        for (int i = 0; i < CONTESTED_HOLDS; i++) {
            UUID hold = dueHold(account, HOLD_AMOUNT, due);
            dueHolds.add(hold);
            calls.add(() -> release(hold, "AUCTION_LOST"));
        }
        AtomicReference<CoinHoldExpirationRun> jobRun = new AtomicReference<>();
        calls.add(() -> {
            jobRun.set(expirationJob.expireDueHolds());
            return null;
        });

        Run run = ConcurrentHoldCommands.fire(calls);

        assertTrue(run.errors().isEmpty(), "no technical failure: " + run.errors());
        assertNotNull(jobRun.get());
        // The job lists the whole table, so its counts may include due holds of other classes:
        // only this account's holds are checked one by one.
        int expired = 0;
        for (UUID hold : dueHolds) {
            assertEquals("RELEASED", holdStatus(hold));
            assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? AND event_type IN "
                    + "('HOLD_RELEASED', 'HOLD_EXPIRED')", hold.toString()), "one release event per hold");
            int byTheJob = count("SELECT COUNT(*) FROM coin_holds WHERE id = ? AND release_reason = 'TTL_EXPIRED'",
                    hold.toString());
            assertEquals(byTheJob, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                    + "AND event_type = 'HOLD_EXPIRED'", hold.toString()), "the event matches who released it");
            expired += byTheJob;
        }
        assertTrue(jobRun.get().expired() >= expired, "the job counts at least what it released here");
        long released = run.answered().stream().filter(id -> "HOLD_RELEASED".equals(replyTo(id))).count();
        long lostToTheJob = run.answered().stream().map(this::rejectionReason).filter("INVALID_HOLD_STATE"::equals)
                .count();
        assertEquals(CONTESTED_HOLDS - expired, released, "a release that won answers HOLD_RELEASED");
        assertEquals(expired, lostToTheJob, "a release the job beat is told the hold already moved");
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", account.id().toString()),
                "releasing never debits");
        assertEquals(0, BigDecimal.ZERO.compareTo(balance(account, "reserved_balance")));
        assertReservedMatchesPending(account);
    }

    @Test
    @DisplayName("la misma confirmacion entregada varias veces a la vez debita una sola vez")
    void theSameConfirmDeliveredSeveralTimesAtOnceDebitsOnce() throws Exception {
        Account account = account("1000.00");
        UUID hold = createdHold(account, HoldOrderType.DIRECT_PURCHASE, "40.00");
        String eventId = UUID.randomUUID().toString();
        List<Call> calls = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            calls.add(() -> {
                sendAs(eventId, "HOLD_CONFIRM_REQUESTED", confirmPayload(hold));
                return eventId;
            });
        }

        Run run = ConcurrentHoldCommands.fire(calls);

        assertTrue(run.errors().isEmpty(), "no technical failure: " + run.errors());
        assertEquals("COMMITTED", holdStatus(hold));
        assertEquals(1, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", account.id().toString()),
                "one debit, whatever the number of deliveries");
        // Every reply row of this event id, of any type: without idempotency the redeliveries would
        // run the service again and add HOLD_REJECTED (INVALID_HOLD_STATE) rows next to the confirmation.
        assertEquals(List.of("HOLD_CONFIRMED"), jdbc.queryForList("SELECT event_type FROM outbox_events WHERE "
                + "JSON_UNQUOTE(JSON_EXTRACT(payload, '$.correlation_id')) = ?", String.class, eventId),
                "the redeliveries resend the same reply row and never run the service again");
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ? "
                + "AND result_payload IS NOT NULL", eventId), "one idempotency row, with the saved reply");
        assertEquals(0, amount("960.00").compareTo(balance(account, "total_balance")));
        assertReservedMatchesPending(account);
    }

    @Test
    @DisplayName("aumentar y confirmar una oferta a la vez debita lo que el hold tenia al confirmar")
    void increaseAndConfirmOfOneBidDebitTheAmountTheHoldHadWhenConfirmed() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            Account account = account("1000.00");
            UUID bid = createdHold(account, HoldOrderType.AUCTION_BID, "100.00");

            Run run = ConcurrentHoldCommands.fire(List.of(() -> increase(bid, "150.00"), () -> confirm(bid)));

            assertTrue(run.errors().isEmpty(), "no technical failure: " + run.errors());
            assertEquals("COMMITTED", holdStatus(bid), "the confirm always lands");
            BigDecimal held = jdbc.queryForObject("SELECT amount FROM coin_holds WHERE id = ?", BigDecimal.class,
                    bid.toString());
            BigDecimal debit = jdbc.queryForObject("SELECT amount FROM coins_ledgers WHERE account_id = ?",
                    BigDecimal.class, account.id().toString());
            assertEquals(0, held.negate().compareTo(debit), "the debit is the amount of the confirmed hold");
            assertEquals(0, amount("1000.00").subtract(held).compareTo(balance(account, "total_balance")));
            assertReservedMatchesPending(account);
        }
    }

    @Test
    @DisplayName("varios lotes de la misma meta a la vez cobran cada aporte una sola vez")
    void severalBatchesOfOneGoalAtOnceChargeEachContributionOnce() throws Exception {
        String goal = UUID.randomUUID().toString();
        List<Account> contributors = new ArrayList<>();
        List<UUID> contributions = new ArrayList<>();
        for (int i = 0; i < GOAL_CONTRIBUTIONS; i++) {
            Account account = account("100.00");
            contributors.add(account);
            create(account, goal, HoldOrderType.COLLECTIVE_PURCHASE, HOLD_AMOUNT);
            contributions.add(holdOf(account, goal));
        }
        BigDecimal total = amount(HOLD_AMOUNT).multiply(BigDecimal.valueOf(GOAL_CONTRIBUTIONS));
        List<Call> calls = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            calls.add(() -> charge(goal, contributions, total, CollectiveSettlement.GOAL_REACHED));
        }

        Run run = ConcurrentHoldCommands.fire(calls);

        assertTrue(run.errors().isEmpty(), "no technical failure: " + run.errors());
        assertTrue(run.answered().stream().allMatch(id -> "COLLECTIVE_PURCHASE_CONFIRMED".equals(replyTo(id))),
                "a batch that finds the goal charged answers the first charge");
        for (Account account : contributors) {
            assertEquals(1, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?",
                    account.id().toString()), "one debit per contributor");
            assertEquals(0, amount("90.00").compareTo(balance(account, "total_balance")));
            assertReservedMatchesPending(account);
        }
    }

    @Test
    @DisplayName("un lote y la liberacion de uno de sus aportes a la vez: todo el lote o nada")
    void aBatchAndTheReleaseOfOneOfItsContributionsAreAllOrNothing() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String goal = UUID.randomUUID().toString();
            List<Account> contributors = new ArrayList<>();
            List<UUID> contributions = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                Account account = account("100.00");
                contributors.add(account);
                create(account, goal, HoldOrderType.COLLECTIVE_PURCHASE, HOLD_AMOUNT);
                contributions.add(holdOf(account, goal));
            }
            UUID late = contributions.get(contributions.size() - 1);
            BigDecimal total = amount(HOLD_AMOUNT).multiply(BigDecimal.valueOf(contributions.size()));

            Run run = ConcurrentHoldCommands.fire(List.of(
                    () -> charge(goal, contributions, total, CollectiveSettlement.GOAL_REACHED),
                    () -> release(late, "COLLECTIVE_LATE_CONTRIBUTION")));

            assertTrue(run.errors().isEmpty(), "no technical failure: " + run.errors());
            int debits = 0;
            for (Account account : contributors) {
                debits += count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", account.id().toString());
                assertReservedMatchesPending(account);
            }
            boolean releaseWon = "RELEASED".equals(holdStatus(late));
            for (UUID contribution : contributions.subList(0, contributions.size() - 1)) {
                assertEquals(releaseWon ? "PENDING" : "COMMITTED", holdStatus(contribution),
                        "the other contributions follow the batch, never the release");
            }
            if (releaseWon) {
                assertEquals(0, debits, "the release won: nobody pays");
                assertEquals("HOLD_SET_MISMATCH", rejectionReason(run.answered().get(0)));
            } else {
                assertEquals(contributions.size(), debits, "the batch won: everybody pays once");
                assertEquals("INVALID_HOLD_STATE", rejectionReason(run.answered().get(1)));
            }
        }
    }

    /**
     * The branch the race above never reached: the batch wins. Made deterministic with a lock held
     * by the test: the batch charges the first contribution in its order (the one that will be
     * released), keeps that account locked and waits on the second account, which the test holds.
     * Only then the release is sent, and it has to wait for the batch. When the test lets go, the
     * batch charges everyone and the release finds the contribution already COMMITTED.
     */
    @Test
    @DisplayName("un lote que ya tomo la cuenta de un aporte cobra a todos y su liberacion se rechaza")
    void aBatchThatHoldsTheAccountOfAContributionChargesEveryoneAndItsReleaseIsRejected() throws Exception {
        String goal = UUID.randomUUID().toString();
        List<Account> contributors = new ArrayList<>();
        List<UUID> contributions = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Account account = account("100.00");
            contributors.add(account);
            create(account, goal, HoldOrderType.COLLECTIVE_PURCHASE, HOLD_AMOUNT);
            contributions.add(holdOf(account, goal));
        }
        // The batch locks the accounts in UUID order (CollectiveChargeProcessor.CHARGE_ORDER).
        List<Account> chargeOrder = contributors.stream().sorted(Comparator.comparing(Account::id)).toList();
        Account first = chargeOrder.get(0);
        Account second = chargeOrder.get(1);
        UUID released = holdOf(first, goal);
        BigDecimal total = amount(HOLD_AMOUNT).multiply(BigDecimal.valueOf(contributions.size()));
        ExecutorService pool = Executors.newFixedThreadPool(2, TestOrganizations.TEST_ORGANIZATION_THREADS);
        try (Connection observer = rootConnection(); Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            lockAccount(holder, second);
            Future<String> batch = pool.submit(() -> charge(goal, contributions, total,
                    CollectiveSettlement.GOAL_REACHED));
            // The batch charged the first account and now waits on the second one.
            awaitLockWaiters(observer, 1);
            Future<String> release = pool.submit(() -> release(released, "COLLECTIVE_LATE_CONTRIBUTION"));
            // The release waits on the first account, which the batch keeps until it commits.
            awaitLockWaiters(observer, 2);
            holder.rollback();

            assertEquals("COLLECTIVE_PURCHASE_CONFIRMED", replyTo(batch.get(WAIT_SECONDS, TimeUnit.SECONDS)));
            assertEquals("INVALID_HOLD_STATE", rejectionReason(release.get(WAIT_SECONDS, TimeUnit.SECONDS)),
                    "the release finds the contribution already charged");
        } finally {
            pool.shutdownNow();
        }
        for (UUID contribution : contributions) {
            assertEquals("COMMITTED", holdStatus(contribution), "the batch charged every contribution");
        }
        for (Account account : contributors) {
            assertEquals(1, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", account.id().toString()),
                    "one debit per contributor");
            assertEquals(0, amount("90.00").compareTo(balance(account, "total_balance")));
            assertReservedMatchesPending(account);
        }
    }

    /**
     * A connection that can read performance_schema, which the test user of the container cannot.
     * Testcontainers gives root the same password as the test user.
     */
    private Connection rootConnection() throws SQLException {
        HikariDataSource hikari = (HikariDataSource) dataSource;
        return DriverManager.getConnection(hikari.getJdbcUrl(), "root", hikari.getPassword());
    }

    /** Takes the row lock of the account and keeps it until the connection rolls back. */
    private static void lockAccount(Connection connection, Account account) throws SQLException {
        try (PreparedStatement lock = connection.prepareStatement(
                "SELECT id FROM student_accounts WHERE id = ? FOR UPDATE")) {
            lock.setString(1, account.id().toString());
            lock.executeQuery().close();
        }
    }

    /** Waits until that many transactions are blocked on a row lock, polling performance_schema. */
    private static void awaitLockWaiters(Connection observer, int waiters) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (System.nanoTime() < deadline) {
            try (PreparedStatement query = observer.prepareStatement(
                    "SELECT COUNT(DISTINCT REQUESTING_ENGINE_TRANSACTION_ID) FROM performance_schema.data_lock_waits");
                 ResultSet result = query.executeQuery()) {
                if (result.next() && result.getInt(1) >= waiters) {
                    return;
                }
            }
            TimeUnit.MILLISECONDS.sleep(20);
        }
        throw new IllegalStateException("never saw " + waiters + " transactions waiting for a lock");
    }
}
