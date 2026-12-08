package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldExpirationService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * HU103: a confirm and the expiration job racing on a hold that already expired, against
 * real MySQL 8. Both lock the account first and the hold second, so they serialize; and
 * since a confirm never charges an expired hold, the job always wins: the hold ends
 * RELEASED/TTL_EXPIRED, nothing is debited and the confirm is rejected, either because the
 * hold expired or because the job released it first.
 * DELETE is fixture-only: the application never deletes holds, ledger entries nor accounts.
 */
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.coins.writer.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300",
        "app.holds.expiration.enabled=true"
})
class CoinHoldConfirmExpirationRaceMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final int ROUNDS = 5;
    private static final long TIMEOUT_SECONDS = 30;

    @Autowired
    private HoldTransactionService holdService;
    @Autowired
    private CoinHoldExpirationService expiration;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private CoinHoldRepository holds;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JdbcTemplate jdbc;

    private String student;
    private String course;
    private UUID accountId;

    @BeforeEach
    void openAccount() {
        student = UUID.randomUUID().toString();
        course = UUID.randomUUID().toString();
        accountId = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(student, course),
                    UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalBalance(new BigDecimal("1000.00"));
            accounts.saveLocked(account);
            return account.getAccountId();
        });
    }

    @AfterEach
    void deleteCreatedData() {
        jdbc.update("DELETE FROM outbox_events WHERE aggregate_type = 'COIN_HOLD' AND aggregate_id IN"
                + " (SELECT id FROM coin_holds WHERE account_id = ?)", accountId.toString());
        LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM student_accounts WHERE id = ?", accountId.toString());
    }

    @Test
    void aConfirmRacingTheJobOnAnExpiredHoldNeverDebits() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < ROUNDS; round++) {
                UUID hold = insertPending(Instant.now().minusSeconds(60));
                CountDownLatch start = new CountDownLatch(1);
                Future<Throwable> confirm = pool.submit(() -> {
                    start.await();
                    try {
                        transaction.executeWithoutResult(status -> holdService.confirmHold(hold));
                        return null;
                    } catch (RuntimeException rejected) {
                        return rejected;
                    }
                });
                Future<Boolean> job = pool.submit(() -> {
                    start.await();
                    return transaction.execute(status -> expiration.expireHold(hold));
                });

                start.countDown();

                assertInstanceOf(InvalidHoldStateException.class, confirm.get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                        "round " + round + ": the confirm must be rejected");
                assertTrue(job.get(TIMEOUT_SECONDS, TimeUnit.SECONDS), "round " + round + ": the job releases it");
                assertEquals("RELEASED", holdColumn(hold, "status"));
                assertEquals("TTL_EXPIRED", holdColumn(hold, "release_reason"));
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(0, balance("reserved_balance").signum());
        assertEquals(0, new BigDecimal("1000.00").compareTo(balance("total_balance")));
        Integer debits = jdbc.queryForObject("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?",
                Integer.class, accountId.toString());
        assertEquals(0, debits == null ? 0 : debits);
    }

    private UUID insertPending(Instant expiresAt) {
        return transaction.execute(status -> {
            StudentAccount locked = accounts.lockById(accountId);
            CoinHoldEntity hold = CoinHoldEntity.create(new HoldOwner(accountId, student, course),
                    new HoldOrder(UUID.randomUUID().toString(), HoldOrderType.DIRECT_PURCHASE,
                            new BigDecimal("100.00")),
                    expiresAt, SystemActor.systemUserId());
            holds.insert(hold);
            entityOf(locked).setReservedBalance(locked.getReservedBalance().add(hold.getAmount()));
            accounts.saveLocked(locked);
            return hold.getId();
        });
    }

    private String holdColumn(UUID holdId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM coin_holds WHERE id = ?", String.class,
                holdId.toString());
    }

    private BigDecimal balance(String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM student_accounts WHERE id = ?",
                BigDecimal.class, accountId.toString());
    }
}
