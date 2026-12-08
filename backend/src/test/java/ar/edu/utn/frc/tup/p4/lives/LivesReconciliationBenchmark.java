package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinsReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.InitialLivesPort;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationJob;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsReconciliationJob;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Medicion de las conciliaciones nocturnas de vidas y monedas, contra el MySQL de
 * Testcontainers. No es un test del build: el nombre no termina en Test, asi
 * que el verify no la corre. Se corre a mano:
 *
 * <pre>./mvnw test -Dtest=LivesReconciliationBenchmark -Dbenchmark.accounts=2000 -Djacoco.skip=true</pre>
 *
 * <p>Carga las cuentas por los caminos de la aplicacion (alta con su credito
 * inicial, una compra cada tres cuentas y una perdida cada cuatro) y descuadra
 * el 1 %, para que tambien corra el camino de las alertas. Despues corre el
 * job tres veces y anota en target/benchmark/lives-reconciliation.txt la
 * duracion de cada corrida y, con al menos 1000 cuentas, la latencia de diez compras
 * simultaneas a la primera corrida. Es la misma duracion que
 * mide accounting.lives.reconciliation.duration. El resultado se escribe en
 * docs/observability/metrics.md, seccion "Conciliacion de vidas".</p>
 */
@TestPropertySource(properties = {"app.lives.writer.enabled=true", "app.lives.reconciliation.enabled=true",
        "app.lives.reconciliation.job-enabled=true", "app.lives.reconciliation.batch-size=200",
        "app.lives.reconciliation.cron=0 30 4 * * *", "app.coins.writer.enabled=true",
        "app.coins.reconciliation.enabled=true", "app.coins.reconciliation.job-enabled=true"})
class LivesReconciliationBenchmark extends AbstractMySqlIntegrationTest {

    /** El log de los tests no muestra INFO: el resultado va a un archivo. */
    private static final Path RESULTS = Path.of("target", "benchmark", "lives-reconciliation.txt");
    private static final String USER = "3f1c2b7a-9d4e-4c61-8a2b-5e6f7a8b9c0d";
    private static final int RUNS = 3;
    private static final int DISCREPANCY_EVERY = 100;

    @Autowired
    private LivesReconciliationJob job;
    @Autowired
    private CoinsReconciliationJob coinsJob;
    @Autowired
    private LivesLedgerWriteService writer;
    @Autowired
    private InitialLivesPort initialLives;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<UUID> createdAccounts = new ArrayList<>();

    @AfterEach
    void deleteCreatedData() {
        // Exclusivo de la medicion: la aplicacion nunca borra asientos ni cuentas.
        for (UUID id : createdAccounts) {
            jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id = ?", id.toString());
            LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ?", id.toString());
            jdbcTemplate.update("DELETE FROM student_accounts WHERE id = ?", id.toString());
        }
        createdAccounts.clear();
    }

    @Test
    void measureNightlyReconciliation() throws Exception {
        int accountCount = Integer.getInteger("benchmark.accounts", 2000);
        String cohort = UUID.randomUUID().toString();
        long seedStart = System.nanoTime();
        int discrepancies = 0;
        for (int i = 0; i < accountCount; i++) {
            UUID accountId = enroll(new AccountKey(UUID.randomUUID().toString(), cohort));
            if (i % 3 == 0) {
                buyLife(accountId);
            }
            if (i % 4 == 0) {
                loseLife(accountId);
            }
            if (i % DISCREPANCY_EVERY == 0) {
                jdbcTemplate.update("UPDATE student_accounts SET current_lives = current_lives + 1 WHERE id = ?",
                        accountId.toString());
                discrepancies++;
            }
        }
        write(Instant.now() + " seed: " + accountCount + " accounts in "
                + Duration.ofNanos(System.nanoTime() - seedStart).toMillis() + " ms");

        for (int run = 1; run <= RUNS; run++) {
            LivesReconciliationRunSummary summary = run == 1 && accountCount >= 1000
                    ? runWithConcurrentPurchases() : runWithinDeadline(job::run);
            long millis = Duration.between(summary.startedAt(), summary.finishedAt()).toMillis();
            write("run " + run + ": " + summary.checkedAccounts() + " accounts, " + summary.discrepancyAccounts()
                    + " discrepancies, " + summary.inconclusiveAccounts() + " inconclusive, " + millis + " ms ("
                    + millis * 1000 / Math.max(1, summary.checkedAccounts()) + " ms per 1000 accounts)");
            assertEquals(discrepancies, summary.discrepancyAccounts(), "only the tampered accounts are flagged");
        }
        CoinsReconciliationRunSummary coins = runWithinDeadline(coinsJob::run);
        write("coins: " + coins.checkedAccounts() + " accounts, " + coins.discrepancyAccounts()
                + " discrepancies, " + coins.inconclusiveAccounts() + " inconclusive, "
                + Duration.between(coins.startedAt(), coins.finishedAt()).toMillis() + " ms");
        assertEquals(0, coins.discrepancyAccounts(), "every seeded account has a zero coin balance and ledger");
        assertEquals(0, coins.inconclusiveAccounts());
    }

    private LivesReconciliationRunSummary runWithConcurrentPurchases() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        Future<LivesReconciliationRunSummary> running = executor.submit(job::run);
        List<Long> purchaseMillis = new ArrayList<>();
        int overlappingPurchases = 0;
        try {
            for (int sample = 0; sample < 10; sample++) {
                if (!running.isDone()) {
                    overlappingPurchases++;
                }
                long started = System.nanoTime();
                UUID accountId = createdAccounts.get(sample + 1);
                Future<?> purchase = executor.submit(() -> {
                    try (OrganizationContext.Scope ignored =
                                 OrganizationContext.open(TestOrganizations.TEST_ORGANIZATION_ID)) {
                        buyLife(accountId);
                    }
                });
                purchase.get(15, TimeUnit.SECONDS);
                purchaseMillis.add(Duration.ofNanos(System.nanoTime() - started).toMillis());
            }
            LivesReconciliationRunSummary summary = running.get(300, TimeUnit.SECONDS);
            purchaseMillis.sort(Long::compareTo);
            write("concurrent purchases: " + overlappingPurchases + " overlapped the reconciliation; "
                    + "p95=" + purchaseMillis.get(9) + " ms, max=" + purchaseMillis.get(9) + " ms");
            assertTrue(overlappingPurchases > 0, "the write probe must overlap the reconciliation");
            return summary;
        } finally {
            running.cancel(true);
            executor.shutdownNow();
        }
    }

    private static <T> T runWithinDeadline(Callable<T> operation) throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<T> running = executor.submit(operation);
        try {
            return running.get(300, TimeUnit.SECONDS);
        } finally {
            running.cancel(true);
            executor.shutdownNow();
        }
    }

    private static void write(String line) throws IOException {
        Files.createDirectories(RESULTS.getParent());
        Files.writeString(RESULTS, line + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        System.out.println("BENCHMARK " + line);
    }

    private UUID enroll(AccountKey key) {
        UUID accountId = transactionTemplate.execute(status -> {
            String enrollmentId = UUID.randomUUID().toString();
            StudentAccount account = accounts.create(key, enrollmentId, USER);
            initialLives.initialize(account, new LifeParameters(1, 3, 5), enrollmentId);
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        createdAccounts.add(accountId);
        return accountId;
    }

    private void buyLife(UUID accountId) {
        transactionTemplate.executeWithoutResult(status -> {
            StudentAccount account = accounts.lockById(accountId);
            int livesAfter = account.getCurrentLives() + 1;
            entityOf(account).setCurrentLives(livesAfter);
            accounts.saveLocked(account);
            writer.recordCreditEntry(accountId, 1, livesAfter, LifeMovementType.LIFE_PURCHASE_CREDIT,
                    UUID.randomUUID().toString(), SystemActor.systemUserId());
        });
    }

    private void loseLife(UUID accountId) {
        transactionTemplate.executeWithoutResult(status -> {
            StudentAccount account = accounts.lockById(accountId);
            int livesAfter = account.getCurrentLives() - 1;
            entityOf(account).setCurrentLives(livesAfter);
            entityOf(account).setTotalLivesLost(account.getTotalLivesLost() + 1);
            accounts.saveLocked(account);
            writer.recordChallengeDeduct(accountId, livesAfter, UUID.randomUUID().toString(),
                    SystemActor.systemUserId());
        });
    }
}
