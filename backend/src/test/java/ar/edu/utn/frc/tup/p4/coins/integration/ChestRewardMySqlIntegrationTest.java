package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestRewardResponse;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChestAttemptConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChestRewardRejectedException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coins.ChestRewardService;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The chest reward against MySQL: one credit per attempt, also under concurrency. */
@TestPropertySource(properties = "app.coins.writer.enabled=true")
class ChestRewardMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    private static final BigDecimal TWO = new BigDecimal("2");
    private static final int RACE_ROUNDS = 10;
    private static final String OTHER_ORGANIZATION = "99999999-9999-4999-8999-999999999999";

    @Autowired
    private ChestRewardService chestRewards;

    @Autowired
    private CoinsLedgerRepository ledgerRepository;

    private final String cohort = UUID.randomUUID().toString();

    private String newStudent() {
        String student = UUID.randomUUID().toString();
        createAccount(student, cohort);
        return student;
    }

    private ChestRewardResponse credit(String student, UUID attempt, BigDecimal amount) {
        return chestRewards.credit(student, cohort, attempt, amount, "roadmap-service");
    }

    @Test
    @DisplayName("a win credits the balance, writes the entry and its event, and touches no lives")
    void aWinCredits() {
        String student = newStudent();
        UUID account = accountOf(student);
        UUID attempt = UUID.randomUUID();

        ChestRewardResponse response = credit(student, attempt, TWO);

        assertEquals(ChestRewardResponse.Status.APPLIED, response.status());
        assertEquals(0, new BigDecimal("2.00").compareTo(persistedBalance(account)));
        assertEquals(1, ledgerRows(account));
        assertEquals(1, outboxRows(account));
        assertEquals("BALANCE_CREDITED", jdbcTemplate.queryForObject(
                "SELECT event_type FROM outbox_events WHERE aggregate_id = ?", String.class, account.toString()));
        CoinsLedgerEntryEntity entry = transactionTemplate.execute(
                status -> ledgerRepository.findChestReward(attempt.toString()).orElseThrow());
        assertEquals(CoinMovementType.CHEST_REWARD_CREDIT, entry.getMovementType());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ?", Integer.class, account.toString()));
    }

    @Test
    @DisplayName("a retry confirms the original credit and changes nothing")
    void aRetryConfirms() {
        String student = newStudent();
        UUID account = accountOf(student);
        UUID attempt = UUID.randomUUID();
        ChestRewardResponse first = credit(student, attempt, TWO);

        // Another win in between: the retry still reports the balance its own entry left.
        credit(student, UUID.randomUUID(), TWO);
        ChestRewardResponse retry = credit(student, attempt, new BigDecimal("2.00"));

        assertEquals(ChestRewardResponse.Status.ALREADY_APPLIED, retry.status());
        assertEquals(first.ledgerEntryId(), retry.ledgerEntryId());
        assertEquals(0, new BigDecimal("2.00").compareTo(retry.balanceAfter()));
        assertEquals(0, new BigDecimal("4.00").compareTo(persistedBalance(account)));
        assertEquals(2, ledgerRows(account));
    }

    @Test
    @DisplayName("concurrent requests of one attempt write a single credit")
    void concurrentRequestsCreditOnce() throws Exception {
        String student = newStudent();
        UUID account = accountOf(student);
        UUID attempt = UUID.randomUUID();
        int requests = 8;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        try {
            List<Callable<ChestRewardResponse>> calls = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                calls.add(() -> {
                    try (OrganizationContext.Scope ignored = OrganizationContext.open(
                            TestOrganizations.TEST_ORGANIZATION_ID)) {
                        return credit(student, attempt, TWO);
                    }
                });
            }
            int applied = 0;
            for (Future<ChestRewardResponse> result : pool.invokeAll(calls)) {
                if (result.get().status() == ChestRewardResponse.Status.APPLIED) {
                    applied++;
                }
            }
            assertEquals(1, applied);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, ledgerRows(account));
        assertEquals(0, new BigDecimal("2.00").compareTo(persistedBalance(account)));
    }

    @Test
    @DisplayName("the attempt with another amount or another student is a conflict and writes nothing")
    void reusingTheAttemptWithOtherDataIsAConflict() {
        String student = newStudent();
        String other = newStudent();
        UUID attempt = UUID.randomUUID();
        credit(student, attempt, TWO);

        assertThrows(ChestAttemptConflictException.class, () -> credit(student, attempt, BigDecimal.TEN));
        assertThrows(ChestAttemptConflictException.class, () -> credit(other, attempt, TWO));

        assertEquals(1, ledgerRows(accountOf(student)));
        assertEquals(0, ledgerRows(accountOf(other)));
    }

    @Test
    @DisplayName("the account of another organization reads as missing and is not credited")
    void anotherOrganizationIsRejected() {
        String student = newStudent();
        UUID account = accountOf(student);

        try (OrganizationContext.Scope ignored = OrganizationContext.open(OTHER_ORGANIZATION)) {
            assertThrows(AccountNotFoundException.class, () -> credit(student, UUID.randomUUID(), TWO));
        }

        assertEquals(0, ledgerRows(account));
    }

    @Test
    @DisplayName("the attempt already used in another organization is a conflict, audited, and writes nothing")
    void theAttemptIsUniqueAcrossOrganizations() {
        String student = newStudent();
        String other = UUID.randomUUID().toString();
        UUID otherAccount;
        try (OrganizationContext.Scope ignored = OrganizationContext.open(OTHER_ORGANIZATION)) {
            otherAccount = createAccount(other, cohort);
        }
        UUID attempt = UUID.randomUUID();
        credit(student, attempt, TWO);

        try (AuditLogCapture audit = AuditLogCapture.start();
             OrganizationContext.Scope ignored = OrganizationContext.open(OTHER_ORGANIZATION)) {
            assertThrows(ChestAttemptConflictException.class, () -> credit(other, attempt, TWO));

            Map<String, String> fields = AuditLogCapture.fields(audit.lines("CHEST_REWARD_CREDITED").get(0));
            assertEquals("REJECTED", fields.get("result"));
            assertEquals("ATTEMPT_ALREADY_USED", fields.get("reason"));
            assertEquals(otherAccount.toString(), fields.get("accountId"));
            assertEquals(attempt.toString(), fields.get("reference"));
        }

        assertEquals(0, ledgerRows(otherAccount));
        assertEquals(0, new BigDecimal("0.00").compareTo(persistedBalance(otherAccount)));
        assertEquals(1, ledgerRows(accountOf(student)));
    }

    @Test
    @DisplayName("an inactive account gets no credit, but a retry still confirms an earlier one")
    void anInactiveAccount() {
        String student = newStudent();
        UUID account = accountOf(student);
        UUID attempt = UUID.randomUUID();
        credit(student, attempt, TWO);
        jdbcTemplate.update("UPDATE student_accounts SET is_active = FALSE WHERE id = ?", account.toString());

        assertEquals(ChestRewardResponse.Status.ALREADY_APPLIED, credit(student, attempt, TWO).status());
        assertThrows(AccountInactiveException.class, () -> credit(student, UUID.randomUUID(), TWO));
        assertEquals(1, ledgerRows(account));
    }

    @Test
    @DisplayName("one attempt in two accounts at once: one credit and a 409, never a 500")
    void concurrentFirstRequestsOfTwoAccountsConflict() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < RACE_ROUNDS; round++) {
                UUID attempt = UUID.randomUUID();
                CyclicBarrier together = new CyclicBarrier(2);
                List<Future<ChestRewardResponse>> results = List.of(
                        pool.submit(racer(newStudent(), attempt, together)),
                        pool.submit(racer(newStudent(), attempt, together)));
                int applied = 0;
                int conflicts = 0;
                for (Future<ChestRewardResponse> result : results) {
                    try {
                        assertEquals(ChestRewardResponse.Status.APPLIED, result.get().status());
                        applied++;
                    } catch (ExecutionException failure) {
                        assertInstanceOf(ChestAttemptConflictException.class, failure.getCause());
                        conflicts++;
                    }
                }
                assertEquals(1, applied);
                assertEquals(1, conflicts);
                assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM coins_ledgers "
                        + "WHERE source_reference_id = ?", Integer.class, attempt.toString()));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private Callable<ChestRewardResponse> racer(String student, UUID attempt, CyclicBarrier together) {
        return () -> {
            try (OrganizationContext.Scope ignored = OrganizationContext.open(
                    TestOrganizations.TEST_ORGANIZATION_ID)) {
                together.await();
                return credit(student, attempt, TWO);
            }
        };
    }

    @Test
    @DisplayName("the unique index rejects a second credit of the attempt, whatever the account")
    void theIndexIsTheLastDefense() {
        UUID first = accountOf(newStudent());
        UUID second = accountOf(newStudent());
        String attempt = UUID.randomUUID().toString();
        insert(first, attempt);

        assertThrows(DataIntegrityViolationException.class, () -> insert(second, attempt));
        assertEquals(0, ledgerRows(second));
    }

    @Test
    @DisplayName("a reward that would pass the DECIMAL(12,2) of the balance is refused, not a database error")
    void aRewardThatWouldOverflowTheBalance() {
        String student = newStudent();
        UUID account = accountOf(student);
        jdbcTemplate.update("UPDATE student_accounts SET total_balance = 9999999999.00 WHERE id = ?",
                account.toString());

        // The credit rolls back, but its audit line is written apart and stays (recordNow).
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            ChestRewardRejectedException refused = assertThrows(ChestRewardRejectedException.class,
                    () -> credit(student, UUID.randomUUID(), TWO));

            assertEquals(ApiErrorCode.CHEST_REWARD_BALANCE_OVERFLOW, refused.getErrorCode());
            assertRejectedLine(audit, account, "CHEST_REWARD_BALANCE_OVERFLOW");
        }
        assertEquals(0, new BigDecimal("9999999999.00").compareTo(persistedBalance(account)));
        assertEquals(0, ledgerRows(account));
        assertEquals(0, outboxRows(account));
    }

    @Test
    @DisplayName("a reward above the limit of one reward is refused and its attempt stays free")
    void aRewardAboveTheLimit() {
        String student = newStudent();
        UUID account = accountOf(student);
        UUID attempt = UUID.randomUUID();

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            ChestRewardRejectedException refused = assertThrows(ChestRewardRejectedException.class,
                    () -> credit(student, attempt, new BigDecimal("100000.01")));

            assertEquals(ApiErrorCode.CHEST_REWARD_AMOUNT_TOO_LARGE, refused.getErrorCode());
            assertRejectedLine(audit, account, "CHEST_REWARD_AMOUNT_TOO_LARGE");
        }
        assertEquals(0, ledgerRows(account));
        assertEquals(ChestRewardResponse.Status.APPLIED, credit(student, attempt, TWO).status());
    }

    private static void assertRejectedLine(AuditLogCapture audit, UUID account, String reason) {
        List<String> lines = audit.lines("CHEST_REWARD_CREDITED");
        assertEquals(1, lines.size(), "the rejection leaves its audit line although the credit rolls back");
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("REJECTED", fields.get("result"));
        assertEquals(reason, fields.get("reason"));
        assertEquals(account.toString(), fields.get("accountId"));
    }

    private void insert(UUID account, String attempt) {
        transactionTemplate.executeWithoutResult(status -> ledgerRepository.insert(CoinsLedgerEntryEntity.record(
                UUID.randomUUID(), account, TWO, TWO, CoinMovementType.CHEST_REWARD_CREDIT, attempt, null, null,
                null, null, USER)));
    }

    private UUID accountOf(String student) {
        return UUID.fromString(jdbcTemplate.queryForObject(
                "SELECT id FROM student_accounts WHERE student_id = ? AND course_cohort_id = ?",
                String.class, student, cohort));
    }
}
