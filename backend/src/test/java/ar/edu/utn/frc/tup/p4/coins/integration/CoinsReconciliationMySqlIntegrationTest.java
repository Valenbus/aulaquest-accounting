package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.dtos.coins.AccountReconciliationResult;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.dtos.coins.CohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * G12-HU04a against MySQL and the whole application: the discrepancy alert and
 * the ADMIN-only cohort report (T03), and a reconciliation running alongside
 * credits and debits (T07). Nothing is ever corrected.
 */
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {"app.coins.writer.enabled=true", "app.coins.reconciliation.enabled=true"})
class CoinsReconciliationMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    private static final String REPORT_ROUTE = "/api/accounting/courses/{courseId}/coins-reconciliation";

    @Autowired
    private BalanceReconciliationService reconciliation;
    @Autowired
    private CoinsCreditService creditService;
    @Autowired
    private LedgerWriteService ledgerWriteService;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private CoinsLedgerRepository ledgerRepository;

    private UUID creditedAccount(String student, String cohort, String amount) {
        UUID accountId = createAccount(student, cohort);
        credit(accountId, amount);
        return accountId;
    }

    private void credit(UUID accountId, String amount) {
        transactionTemplate.executeWithoutResult(status -> creditService.applyChallengeCredit(
                UUID.randomUUID().toString(), accountId, UUID.randomUUID().toString(), new BigDecimal(amount)));
    }

    /** Drifts the cached balance by SQL: exclusive to the fixture, the application never does it. */
    private void setBalance(UUID accountId, String balance) {
        jdbcTemplate.update("UPDATE student_accounts SET total_balance = ? WHERE id = ?", new BigDecimal(balance),
                accountId.toString());
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String role) {
        return request.header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", USER).header("X-User-Roles", role);
    }

    // ------------------------------------------------------------------ T03: alert and ADMIN report

    @Test
    @DisplayName("a discrepancy leaves a WARN alert with both balances and the account untouched")
    void discrepancyLogsAnAlertWithBothBalances(CapturedOutput output) {
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        UUID accountId = creditedAccount(student, cohort, "40.00");
        setBalance(accountId, "55.00");

        AccountReconciliationResult result = reconciliation.reconcileAccount(accountId);

        String alert = output.getOut().lines()
                .filter(line -> line.contains("COINS_RECONCILIATION_DISCREPANCY account=" + accountId))
                .findFirst().orElseThrow(() -> new AssertionError("no alert line for " + accountId));
        assertAll(
                () -> assertFalse(result.isConsistent()),
                () -> assertEquals(student, result.studentId()),
                () -> assertEquals(cohort, result.courseCohortId()),
                () -> assertTrue(alert.contains("WARN")),
                () -> assertTrue(alert.contains("student=" + student)),
                () -> assertTrue(alert.contains("course=" + cohort)),
                () -> assertTrue(alert.contains("totalBalance observed=55.00 reconstructed=40.00 difference=15.00")),
                () -> assertEquals(0, new BigDecimal("55.00").compareTo(persistedBalance(accountId)),
                        "the balance is not corrected"));
    }

    @Test
    @DisplayName("a consistent account leaves no alert")
    void consistentAccountLeavesNoAlert(CapturedOutput output) {
        UUID accountId = creditedAccount(UUID.randomUUID().toString(), UUID.randomUUID().toString(), "40.00");

        assertTrue(reconciliation.reconcileAccount(accountId).isConsistent());
        assertFalse(output.getOut().contains("COINS_RECONCILIATION_DISCREPANCY account=" + accountId));
    }

    @Test
    @DisplayName("an ADMIN gets the cohort report with the discrepancy and its values, and nothing is corrected")
    void adminReadsCohortReport() throws Exception {
        String cohort = UUID.randomUUID().toString();
        UUID consistent = creditedAccount(UUID.randomUUID().toString(), cohort, "10.00");
        String driftedStudent = UUID.randomUUID().toString();
        UUID drifted = creditedAccount(driftedStudent, cohort, "20.00");
        setBalance(drifted, "25.00");

        mockMvc.perform(as(get(REPORT_ROUTE, cohort), "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.courseCohortId").doesNotExist())
                .andExpect(jsonPath("$.course_cohort_id").value(cohort))
                .andExpect(jsonPath("$.results.length()").value(2))
                .andExpect(jsonPath("$.failures.length()").value(0))
                .andExpect(jsonPath("$.results[?(@.account_id == '" + drifted + "')].student_id")
                        .value(driftedStudent))
                .andExpect(jsonPath("$.results[?(@.account_id == '" + drifted + "')].observed_balance").value(25.0))
                .andExpect(jsonPath("$.results[?(@.account_id == '" + drifted + "')].reconstructed_balance")
                        .value(20.0))
                .andExpect(jsonPath("$.results[?(@.account_id == '" + drifted + "')].difference").value(5.0))
                .andExpect(jsonPath("$.results[?(@.account_id == '" + consistent + "')].difference").value(0.0));
        assertEquals(0, new BigDecimal("25.00").compareTo(persistedBalance(drifted)), "the report corrects nothing");
    }

    @Test
    @DisplayName("the report is ADMIN only: ALUMNO and PROFESOR get 403, no identity gets 401")
    void reportIsAdminOnly() throws Exception {
        String cohort = UUID.randomUUID().toString();

        mockMvc.perform(as(get(REPORT_ROUTE, cohort), "ALUMNO")).andExpect(status().isForbidden());
        mockMvc.perform(as(get(REPORT_ROUTE, cohort), "PROFESOR")).andExpect(status().isForbidden());
        mockMvc.perform(get(REPORT_ROUTE, cohort)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("a batch outside 1..500 answers 400 and a cohort without accounts, an empty report")
    void rejectsInvalidBatchAndReportsEmptyCohort() throws Exception {
        String cohort = UUID.randomUUID().toString();

        mockMvc.perform(as(get(REPORT_ROUTE, cohort).param("batchSize", "0"), "ADMIN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"));
        mockMvc.perform(as(get(REPORT_ROUTE, cohort).param("batchSize", "501"), "ADMIN"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(as(get(REPORT_ROUTE, cohort), "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results.length()").value(0));
    }

    // ------------------------------------------------------------------ T07: never blocks coin operations

    /** Direct-purchase debit as Persona 4 confirms it: balance first, then the ledger entry. */
    private void debit(UUID accountId, String amount, String orderId) {
        transactionTemplate.executeWithoutResult(status -> {
            StudentAccount account = accountAccess.lockById(accountId);
            entityOf(account).setTotalBalance(account.getTotalBalance().subtract(new BigDecimal(amount)));
            accountAccess.saveLocked(account);
            ledgerWriteService.appendDebitEntry(accountId, new BigDecimal(amount),
                    CoinDebitType.DIRECT_PURCHASE_DEBIT, orderId, null);
        });
    }

    @Test
    @DisplayName("reconciling in parallel never blocks nor rejects credits or debits, and reports no false positive")
    void reconciliationDoesNotBlockCoinOperations() throws Exception {
        String cohort = UUID.randomUUID().toString();
        List<UUID> ids = new ArrayList<>();
        for (int index = 0; index < 4; index++) {
            ids.add(createAccount(UUID.randomUUID().toString(), cohort));
        }
        Queue<AccountReconciliationResult> seen = new ConcurrentLinkedQueue<>();
        Queue<UUID> unverified = new ConcurrentLinkedQueue<>();
        AtomicBoolean operationsDone = new AtomicBoolean();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(ids.size() + 1, TestOrganizations.TEST_ORGANIZATION_THREADS);
        try {
            Future<?> reconciler = pool.submit(() -> {
                start.await();
                while (!operationsDone.get()) {
                    CohortReconciliationReport report = reconciliation.reconcileCohort(cohort, 2);
                    seen.addAll(report.results());
                    report.failures().forEach(failure -> unverified.add(failure.accountId()));
                }
                return null;
            });
            List<Future<?>> operations = new ArrayList<>();
            for (UUID accountId : ids) {
                operations.add(pool.submit(() -> {
                    start.await();
                    for (int round = 0; round < 3; round++) {
                        credit(accountId, "30.00");
                        debit(accountId, "10.00", "ord-" + round);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> operation : operations) {
                operation.get(60, TimeUnit.SECONDS);
            }
            operationsDone.set(true);
            reconciler.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        CohortReconciliationReport finalReport = reconciliation.reconcileCohort(cohort, 2);
        assertAll(
                () -> assertFalse(seen.isEmpty(), "the reconciliation ran while operations were going on"),
                () -> assertTrue(unverified.isEmpty(), "no account failed to be verified"),
                () -> assertTrue(seen.stream().allMatch(AccountReconciliationResult::isConsistent),
                        "no in-between snapshot produced a false discrepancy"),
                () -> assertTrue(finalReport.results().stream().allMatch(AccountReconciliationResult::isConsistent)),
                () -> ids.forEach(id -> {
                    assertEquals(0, new BigDecimal("60.00").compareTo(persistedBalance(id)),
                            "three credits of 30 and three debits of 10: none was rejected");
                    assertEquals(6, ledgerRows(id), "every operation left its entry");
                }));
    }

    // ------------------------------------------------------------------ #528: batch read

    @Test
    @DisplayName("#528: the batch sum adds up each account like the per-account sum, and leaves out one without entries")
    void theBatchSumMatchesThePerAccountSum() {
        String cohort = UUID.randomUUID().toString();
        UUID creditedAndDebited = creditedAccount(UUID.randomUUID().toString(), cohort, "10.00");
        debit(creditedAndDebited, "3.50", "ord-batch");
        UUID credited = creditedAccount(UUID.randomUUID().toString(), cohort, "5.00");
        UUID empty = createAccount(UUID.randomUUID().toString(), cohort);

        Map<UUID, BigDecimal> sums = ledgerRepository.sumAmountByAccounts(List.of(creditedAndDebited, credited, empty));

        assertAll(
                () -> assertEquals(0, new BigDecimal("6.50").compareTo(sums.get(creditedAndDebited))),
                () -> assertEquals(0, ledgerRepository.sumAmountByAccount(creditedAndDebited)
                        .compareTo(sums.get(creditedAndDebited))),
                () -> assertEquals(0, new BigDecimal("5.00").compareTo(sums.get(credited))),
                () -> assertFalse(sums.containsKey(empty), "an account without entries is absent"),
                () -> assertTrue(ledgerRepository.sumAmountByAccounts(List.of()).isEmpty()));
    }

    @Test
    @DisplayName("#528: a cohort report reads the batch and still reports the drifted and the empty accounts right")
    void aCohortReportOverTheBatchReadKeepsEveryResult(CapturedOutput output) {
        String cohort = UUID.randomUUID().toString();
        UUID consistent = creditedAccount(UUID.randomUUID().toString(), cohort, "10.00");
        UUID drifted = creditedAccount(UUID.randomUUID().toString(), cohort, "20.00");
        setBalance(drifted, "21.00");
        UUID empty = createAccount(UUID.randomUUID().toString(), cohort);

        CohortReconciliationReport report = reconciliation.reconcileCohort(cohort, 500);

        Map<UUID, AccountReconciliationResult> byAccount = report.results().stream()
                .collect(Collectors.toMap(AccountReconciliationResult::accountId, result -> result));
        assertAll(
                () -> assertEquals(3, report.results().size()),
                () -> assertTrue(report.failures().isEmpty()),
                () -> assertTrue(byAccount.get(consistent).isConsistent()),
                () -> assertTrue(byAccount.get(empty).isConsistent(), "a zero balance without entries matches"),
                () -> assertEquals(0, new BigDecimal("1.00").compareTo(byAccount.get(drifted).difference())),
                () -> assertTrue(output.getOut().contains("COINS_RECONCILIATION_DISCREPANCY account=" + drifted),
                        "the drifted account is confirmed with a lock and alerts"),
                () -> assertFalse(output.getOut().contains("COINS_RECONCILIATION_DISCREPANCY account=" + consistent)));
    }
}
