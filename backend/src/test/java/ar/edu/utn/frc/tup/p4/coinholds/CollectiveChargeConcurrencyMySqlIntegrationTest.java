package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CollectiveChargeProcessor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * HLD-46 of docs/test-plans/03: two collective goals of the same students charged at the same time, each batch
 * listing the accounts in the opposite order. The batch locks its accounts in a fixed order, so the two never
 * wait for each other in a cycle: both are charged and neither ends in a deadlock or a lock timeout.
 * <p>Same properties as {@code CollectiveChargeMySqlIntegrationTest}, so both share one Spring context.
 */
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.holds.collective.enabled=true",
        "app.coins.writer.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300"
})
class CollectiveChargeConcurrencyMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String MARKET = "market-service";
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final long GOAL_TTL_SECONDS = 3600;
    private static final int ROUNDS = 10;
    /** A MySQL lock wait only ends when innodb_lock_wait_timeout (50 s) expires. */
    private static final long WAIT_SECONDS = 120;

    @Autowired
    private CollectiveChargeProcessor processor;

    @Autowired
    private HoldTransactionService holds;

    @Autowired
    private AccountAccessService accounts;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcTemplate jdbc;

    private final List<UUID> createdAccounts = new ArrayList<>();
    private final List<String> commandIds = new ArrayList<>();
    private final List<String> courses = new ArrayList<>();

    @AfterEach
    void deleteCreatedData() {
        // Fixture-only DELETEs: the application never deletes any of these rows.
        commandIds.forEach(id -> jdbc.update("DELETE FROM processed_events WHERE event_id = ?", id));
        courses.forEach(course -> jdbc.update("DELETE FROM outbox_events WHERE partition_key LIKE ?",
                "%" + course + "%"));
        for (UUID account : createdAccounts) {
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                    + "(SELECT id FROM coin_holds WHERE account_id = ?)", account.toString());
            LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        createdAccounts.clear();
        commandIds.clear();
        courses.clear();
    }

    @Test
    void twoGoalsOfTheSameStudentsChargedAtOnceInOppositeOrderAreBothChargedWithoutADeadlock() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2, TestOrganizations.TEST_ORGANIZATION_THREADS);
        try {
            for (int round = 0; round < ROUNDS; round++) {
                String course = UUID.randomUUID().toString();
                courses.add(course);
                String first = UUID.randomUUID().toString();
                String second = UUID.randomUUID().toString();
                UUID ana = account(course, "100.00");
                UUID bruno = account(course, "100.00");
                String anaFirst = contribute(ana, course, first, "10.00");
                String brunoFirst = contribute(bruno, course, first, "15.00");
                String anaSecond = contribute(ana, course, second, "20.00");
                String brunoSecond = contribute(bruno, course, second, "25.00");
                String firstCommand = command();
                String secondCommand = command();
                CountDownLatch go = new CountDownLatch(1);

                Future<?> one = pool.submit(() -> charge(go, firstCommand, first, course, "25.00", anaFirst,
                        brunoFirst));
                Future<?> other = pool.submit(() -> charge(go, secondCommand, second, course, "45.00", brunoSecond,
                        anaSecond));
                go.countDown();
                one.get(WAIT_SECONDS, TimeUnit.SECONDS);
                other.get(WAIT_SECONDS, TimeUnit.SECONDS);

                assertEquals(2, replies(course, "COLLECTIVE_PURCHASE_CONFIRMED"), "round " + round);
                assertEquals(0, replies(course, "COLLECTIVE_PURCHASE_REJECTED"), "round " + round);
                assertAccount(ana, "70.00");
                assertAccount(bruno, "60.00");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- helpers ---------------------------------------------------------------------------

    private UUID account(String course, String balance) {
        UUID accountId = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(UUID.randomUUID().toString(), course),
                    UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalBalance(new BigDecimal(balance));
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        createdAccounts.add(accountId);
        return accountId;
    }

    /** One PENDING contribution of the account to the goal; returns its hold id. */
    private String contribute(UUID accountId, String course, String goal, String amount) {
        String student = jdbc.queryForObject("SELECT student_id FROM student_accounts WHERE id = ?", String.class,
                accountId.toString());
        transaction.executeWithoutResult(status -> holds.createHold(student, course, goal,
                HoldOrderType.COLLECTIVE_PURCHASE, new BigDecimal(amount), GOAL_TTL_SECONDS));
        return jdbc.queryForObject("SELECT id FROM coin_holds WHERE account_id = ? AND order_id = ?", String.class,
                accountId.toString(), goal);
    }

    private String command() {
        String eventId = UUID.randomUUID().toString();
        commandIds.add(eventId);
        return eventId;
    }

    private void charge(CountDownLatch go, String eventId, String goal, String course, String total,
                        String... holdIds) {
        try {
            go.await(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        processor.process(new CollectiveChargeContext(eventId, "COLLECTIVE_PURCHASE_CONFIRM_REQUESTED", MARKET),
                new CollectiveChargeCommand(goal, course, List.of(holdIds).stream().map(UUID::fromString).toList(),
                        new BigDecimal(total), CollectiveSettlement.GOAL_REACHED));
    }

    private int replies(String course, String eventType) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE event_type = ? AND partition_key LIKE ?",
                Integer.class, eventType, "%" + course + "%");
    }

    private void assertAccount(UUID accountId, String total) {
        BigDecimal balance = jdbc.queryForObject("SELECT total_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, accountId.toString());
        assertEquals(0, new BigDecimal(total).compareTo(balance), "total of " + accountId);
        assertEquals(0, jdbc.queryForObject("SELECT reserved_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, accountId.toString()).signum(), "nothing left reserved");
    }
}
