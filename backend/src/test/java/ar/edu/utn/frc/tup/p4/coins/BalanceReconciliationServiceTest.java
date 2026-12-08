package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.AccountingResultCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.dtos.coins.AccountReconciliationResult;
import ar.edu.utn.frc.tup.p4.dtos.coins.ActorIdentity;
import ar.edu.utn.frc.tup.p4.dtos.coins.CohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinsReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.HistoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidCoinsReconciliationRequestException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsBalanceSnapshot;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.impl.coins.BalanceReconciliationServiceImpl;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Coordination tests of the diagnostic service; real transactional consistency lives in the H2 suite. */
@ExtendWith(MockitoExtension.class)
class BalanceReconciliationServiceTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String ADMIN = "7c9e6679-7425-40de-944b-e07fc1f90ae7";

    private final CoinsAccountPort accountPort = mock(CoinsAccountPort.class);
    private final CoinsLedgerRepository repository = mock(CoinsLedgerRepository.class);

    /** Runs the callback immediately without a real transactional resource. */
    private final PlatformTransactionManager noopTransactionManager = new PlatformTransactionManager() {
        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
        }

        @Override
        public void rollback(TransactionStatus status) {
        }
    };

    private final CoinsIdentityProvider identityProvider = mock(CoinsIdentityProvider.class);

    private final BalanceReconciliationServiceImpl service = new BalanceReconciliationServiceImpl(
            accountPort, repository, noopTransactionManager, identityProvider, new AuditLogger());

    // #590: the nightly run reads every organization on purpose, and says so.
    @Test
    void theNightlyRunReadsEveryOrganizationAsGlobalWork() {
        AtomicBoolean readAsGlobal = new AtomicBoolean();
        when(accountPort.findAccountIds(null, 200)).thenAnswer(invocation -> {
            readAsGlobal.set(OrganizationContext.isGlobal());
            return List.of();
        });

        service.reconcileAll(200);

        assertTrue(readAsGlobal.get());
        assertFalse(OrganizationContext.isGlobal(), "the scope closes with the run");
    }

    @Test
    void anAdminReportLeavesOneAuditLineWithTheTotalsOnly() {
        UUID drifted = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID unreadable = UUID.fromString("00000000-0000-0000-0000-000000000003");
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(ADMIN, Set.of("ADMIN")));
        when(accountPort.findAccountIdsByCohort("cohort-1", null, 200))
                .thenReturn(List.of(ACCOUNT, drifted, unreadable));
        when(accountPort.lockById(ACCOUNT)).thenReturn(
                new CoinsAccountHandleStub(ACCOUNT, "s1", "cohort-1", true, new BigDecimal("10.00")));
        when(accountPort.lockById(drifted)).thenReturn(
                new CoinsAccountHandleStub(drifted, "s2", "cohort-1", true, new BigDecimal("99.00")));
        when(accountPort.lockById(unreadable)).thenThrow(new AccountNotFoundException(unreadable));
        when(repository.sumAmountByAccount(ACCOUNT)).thenReturn(new BigDecimal("10.00"));
        when(repository.sumAmountByAccount(drifted)).thenReturn(new BigDecimal("20.00"));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.requestCohortReport("cohort-1", 200);

            List<String> lines = audit.lines("COINS_RECONCILIATION_REQUESTED");
            assertEquals(1, lines.size());
            Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
            assertEquals("USER", fields.get("actorType"));
            assertEquals(ADMIN, fields.get("actor"));
            assertEquals("ADMIN", fields.get("role"));
            assertEquals("SUCCESS", fields.get("result"));
            assertEquals("cohort-1", fields.get("reference"));
            assertEquals("-", fields.get("accountId"));
            assertEquals("cohort-1", fields.get("courseId"));
            assertEquals("200", fields.get("batchSize"));
            assertEquals("3", fields.get("reviewed"));
            assertEquals("1", fields.get("mismatched"));
            assertEquals("1", fields.get("inconclusive"));
            assertFalse(lines.get(0).contains(drifted.toString()));
            assertFalse(lines.get(0).contains("s2"));
        }
    }

    @Test
    void anEmptyCohortStillLeavesAZeroTotalsLine() {
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(ADMIN, Set.of("ADMIN")));
        when(accountPort.findAccountIdsByCohort("cohort-1", null, 200)).thenReturn(List.of());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.requestCohortReport("cohort-1", 200);

            Map<String, String> fields = AuditLogCapture.fields(
                    audit.lines("COINS_RECONCILIATION_REQUESTED").get(0));
            assertEquals("0", fields.get("reviewed"));
            assertEquals("0", fields.get("mismatched"));
            assertEquals("0", fields.get("inconclusive"));
        }
    }

    @Test
    void sec03ANonAdminIsRejectedByTheServiceToo() {
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity("student-1", Set.of("STUDENT")));

        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.requestCohortReport("cohort-1", 200));
        verify(accountPort, never()).findAccountIdsByCohort(any(), any(), anyInt());
    }

    @Test
    void withoutAVerifiedIdentityNothingIsReconciledOrAudited() {
        when(identityProvider.currentActor()).thenThrow(new HistoryAccessDeniedException("no identity"));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(HistoryAccessDeniedException.class, () -> service.requestCohortReport("cohort-1", 200));

            assertTrue(audit.lines("COINS_RECONCILIATION_REQUESTED").isEmpty());
            verify(accountPort, never()).findAccountIdsByCohort(any(), any(), anyInt());
        }
    }

    @Test
    void anInvalidBatchSizeLeavesNoAuditLine() {
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(ADMIN, Set.of("ADMIN")));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(InvalidCoinsReconciliationRequestException.class,
                    () -> service.requestCohortReport("cohort-1", 501));

            assertTrue(audit.lines("COINS_RECONCILIATION_REQUESTED").isEmpty());
        }
    }

    @Test
    void aFailingReportLeavesNoAuditLine() {
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(ADMIN, Set.of("ADMIN")));
        when(accountPort.findAccountIdsByCohort("cohort-1", null, 200))
                .thenThrow(new IllegalStateException("database down"));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(IllegalStateException.class, () -> service.requestCohortReport("cohort-1", 200));

            assertTrue(audit.lines("COINS_RECONCILIATION_REQUESTED").isEmpty());
        }
    }

    @Test
    void reconcileCohortItselfAuditsNothing() {
        when(accountPort.findAccountIdsByCohort("cohort-1", null, 200)).thenReturn(List.of());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.reconcileCohort("cohort-1", 200);

            assertTrue(audit.lines("COINS_RECONCILIATION_REQUESTED").isEmpty());
        }
    }

    @Test
    void consistentAccountReportsZeroDifference() {
        when(accountPort.lockById(ACCOUNT)).thenReturn(
                new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true, new BigDecimal("125.50")));
        when(repository.sumAmountByAccount(ACCOUNT)).thenReturn(new BigDecimal("125.50"));

        AccountReconciliationResult result = service.reconcileAccount(ACCOUNT);

        assertEquals(ACCOUNT, result.accountId());
        assertEquals("student-1", result.studentId());
        assertEquals("cohort-1", result.courseCohortId());
        assertEquals(0, new BigDecimal("125.50").compareTo(result.observedBalance()));
        assertEquals(0, new BigDecimal("125.50").compareTo(result.reconstructedBalance()));
        assertEquals(0, BigDecimal.ZERO.compareTo(result.difference()));
        assertTrue(result.isConsistent());
    }

    @Test
    void mismatchedAccountReportsTheExactDifferenceWithoutCorrectingAnything() {
        when(accountPort.lockById(ACCOUNT)).thenReturn(
                new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true, new BigDecimal("100.00")));
        when(repository.sumAmountByAccount(ACCOUNT)).thenReturn(new BigDecimal("80.00"));

        AccountReconciliationResult result = service.reconcileAccount(ACCOUNT);

        assertFalse(result.isConsistent());
        assertEquals(0, new BigDecimal("20.00").compareTo(result.difference()));
    }

    @Test
    void missingAccountPropagatesTheCanonicalExceptionWithoutWrapping() {
        when(accountPort.lockById(ACCOUNT)).thenThrow(new AccountNotFoundException(ACCOUNT));

        assertThrows(AccountNotFoundException.class, () -> service.reconcileAccount(ACCOUNT));
    }

    @Test
    void reconcileCohortPagesThroughEveryAccountAndAggregatesResults() {
        UUID first = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID second = UUID.fromString("00000000-0000-0000-0000-000000000002");
        when(accountPort.findAccountIdsByCohort("cohort-1", null, 1)).thenReturn(List.of(first));
        when(accountPort.findAccountIdsByCohort("cohort-1", first, 1)).thenReturn(List.of(second));
        when(accountPort.findAccountIdsByCohort("cohort-1", second, 1)).thenReturn(List.of());
        when(accountPort.lockById(first)).thenReturn(
                new CoinsAccountHandleStub(first, "s1", "cohort-1", true, new BigDecimal("10.00")));
        when(accountPort.lockById(second)).thenReturn(
                new CoinsAccountHandleStub(second, "s2", "cohort-1", true, new BigDecimal("20.00")));
        when(repository.sumAmountByAccount(first)).thenReturn(new BigDecimal("10.00"));
        when(repository.sumAmountByAccount(second)).thenReturn(new BigDecimal("20.00"));

        CohortReconciliationReport report = service.reconcileCohort("cohort-1", 1);

        assertEquals("cohort-1", report.courseCohortId());
        assertEquals(2, report.results().size());
        assertEquals(0, report.failures().size());
        assertTrue(report.results().stream().allMatch(AccountReconciliationResult::isConsistent));
    }

    @Test
    void aFailingAccountIsRecordedAndTheRestOfTheBatchStillRuns() {
        UUID first = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID second = UUID.fromString("00000000-0000-0000-0000-000000000002");
        when(accountPort.findAccountIdsByCohort("cohort-1", null, 2)).thenReturn(List.of(first, second));
        when(accountPort.findAccountIdsByCohort("cohort-1", second, 2)).thenReturn(List.of());
        when(accountPort.lockById(first)).thenThrow(new AccountNotFoundException(first));
        when(accountPort.lockById(second)).thenReturn(
                new CoinsAccountHandleStub(second, "s2", "cohort-1", true, new BigDecimal("20.00")));
        when(repository.sumAmountByAccount(second)).thenReturn(new BigDecimal("20.00"));

        CohortReconciliationReport report = service.reconcileCohort("cohort-1", 2);

        assertEquals(1, report.results().size());
        assertEquals(1, report.failures().size());
        assertEquals(first, report.failures().get(0).accountId());
        assertEquals(AccountingResultCode.ACCOUNTING_RECONCILIATION_FAILED, report.failures().get(0).code());
        assertEquals(second, report.results().get(0).accountId());
    }

    @Test
    void batchSizeMustBeBetweenOneAndFiveHundred() {
        assertThrows(InvalidCoinsReconciliationRequestException.class, () -> service.reconcileCohort("cohort-1", 0));
        assertThrows(InvalidCoinsReconciliationRequestException.class,
                () -> service.reconcileCohort("cohort-1", 501));
        assertThrows(InvalidCoinsReconciliationRequestException.class, () -> service.reconcileAll(0));
        assertThrows(InvalidCoinsReconciliationRequestException.class, () -> service.reconcileAll(501));
    }

    @Test
    void anInvalidBatchSizeNamesTheParameterAndItsLimits() {
        InvalidCoinsReconciliationRequestException invalid = assertThrows(
                InvalidCoinsReconciliationRequestException.class, () -> service.reconcileAll(501));

        assertEquals(List.of(FieldErrorDetail.outOfRange("batchSize", 1, 500)), invalid.getFieldErrors());
    }

    @Test
    void reconcileAllVisitsEveryCohortAndCountsEachOutcome() {
        UUID consistent = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID drifted = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID unreadable = UUID.fromString("00000000-0000-0000-0000-000000000003");
        when(accountPort.findAccountIds(null, 2)).thenReturn(List.of(consistent, drifted));
        when(accountPort.findAccountIds(drifted, 2)).thenReturn(List.of(unreadable));
        when(accountPort.lockById(consistent)).thenReturn(
                new CoinsAccountHandleStub(consistent, "s1", "cohort-1", true, new BigDecimal("10.00")));
        when(accountPort.lockById(drifted)).thenReturn(
                new CoinsAccountHandleStub(drifted, "s2", "cohort-2", false, new BigDecimal("99.00")));
        when(accountPort.lockById(unreadable)).thenThrow(new AccountNotFoundException(unreadable));
        when(repository.sumAmountByAccount(consistent)).thenReturn(new BigDecimal("10.00"));
        when(repository.sumAmountByAccount(drifted)).thenReturn(new BigDecimal("20.00"));

        CoinsReconciliationRunSummary summary = service.reconcileAll(2);

        assertEquals(3, summary.checkedAccounts());
        assertEquals(1, summary.consistentAccounts());
        assertEquals(1, summary.discrepancyAccounts());
        assertEquals(1, summary.inconclusiveAccounts());
        assertEquals(List.of(drifted, unreadable), summary.flaggedAccountIds());
        verify(accountPort, never()).findAccountIdsByCohort(any(), any(), anyInt());
    }

    @Test
    void reconcileAllOverNoAccountsIsAnEmptyRun() {
        when(accountPort.findAccountIds(null, 200)).thenReturn(List.of());

        CoinsReconciliationRunSummary summary = service.reconcileAll(200);

        assertEquals(0, summary.checkedAccounts());
        assertTrue(summary.flaggedAccountIds().isEmpty());
    }

    // ------------------------------------------------------------------ #528: batch read

    private static CoinsBalanceSnapshot snapshot(UUID accountId, String student, String balance) {
        return new CoinsBalanceSnapshot(accountId, student, "cohort-1", new BigDecimal(balance));
    }

    @Test
    void aConsistentBatchIsReportedFromTheBatchReadWithoutLockingAnyAccount() {
        UUID first = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID empty = UUID.fromString("00000000-0000-0000-0000-000000000002");
        when(accountPort.findAccountIdsByCohort("cohort-1", null, 200)).thenReturn(List.of(first, empty));
        when(accountPort.findBalanceSnapshots(List.of(first, empty)))
                .thenReturn(List.of(snapshot(first, "s1", "10.00"), snapshot(empty, "s2", "0.00")));
        when(repository.sumAmountByAccounts(List.of(first, empty))).thenReturn(Map.of(first, new BigDecimal("10.00")));

        CohortReconciliationReport report = service.reconcileCohort("cohort-1", 200);

        assertEquals(List.of(first, empty), report.results().stream().map(AccountReconciliationResult::accountId)
                .toList());
        assertTrue(report.results().stream().allMatch(AccountReconciliationResult::isConsistent),
                "an account without entries and a zero balance matches");
        assertEquals("s1", report.results().get(0).studentId());
        verify(accountPort, never()).lockById(any());
        verify(repository, never()).sumAmountByAccount(any());
    }

    @Test
    void aMismatchInTheBatchIsConfirmedWithALockBeforeItCounts() {
        UUID raced = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID drifted = UUID.fromString("00000000-0000-0000-0000-000000000002");
        when(accountPort.findAccountIds(null, 200)).thenReturn(List.of(raced, drifted));
        // raced: a credit landed between the two reads; with the lock it matches.
        when(accountPort.findBalanceSnapshots(List.of(raced, drifted)))
                .thenReturn(List.of(snapshot(raced, "s1", "10.00"), snapshot(drifted, "s2", "99.00")));
        when(repository.sumAmountByAccounts(List.of(raced, drifted)))
                .thenReturn(Map.of(raced, new BigDecimal("15.00"), drifted, new BigDecimal("20.00")));
        when(accountPort.lockById(raced)).thenReturn(
                new CoinsAccountHandleStub(raced, "s1", "cohort-1", true, new BigDecimal("15.00")));
        when(accountPort.lockById(drifted)).thenReturn(
                new CoinsAccountHandleStub(drifted, "s2", "cohort-1", true, new BigDecimal("99.00")));
        when(repository.sumAmountByAccount(raced)).thenReturn(new BigDecimal("15.00"));
        when(repository.sumAmountByAccount(drifted)).thenReturn(new BigDecimal("20.00"));

        CoinsReconciliationRunSummary summary = service.reconcileAll(200);

        assertEquals(1, summary.consistentAccounts());
        assertEquals(1, summary.discrepancyAccounts());
        assertEquals(List.of(drifted), summary.flaggedAccountIds());
        verify(accountPort).lockById(raced);
        verify(accountPort).lockById(drifted);
    }

    @Test
    void anAccountMissingFromTheBatchReadIsReconciledWithALock() {
        UUID missing = UUID.fromString("00000000-0000-0000-0000-000000000001");
        when(accountPort.findAccountIdsByCohort("cohort-1", null, 200)).thenReturn(List.of(missing));
        when(accountPort.findBalanceSnapshots(List.of(missing))).thenReturn(List.of());
        when(accountPort.lockById(missing)).thenThrow(new AccountNotFoundException(missing));

        CohortReconciliationReport report = service.reconcileCohort("cohort-1", 200);

        assertTrue(report.results().isEmpty());
        assertEquals(List.of(missing), report.failures().stream()
                .map(failure -> failure.accountId()).toList());
    }

    @Test
    void aFailingBatchReadFallsBackToOneLockedReadPerAccount() {
        UUID first = UUID.fromString("00000000-0000-0000-0000-000000000001");
        when(accountPort.findAccountIdsByCohort("cohort-1", null, 200)).thenReturn(List.of(first));
        when(accountPort.findBalanceSnapshots(List.of(first))).thenThrow(new IllegalStateException("timeout"));
        when(accountPort.lockById(first)).thenReturn(
                new CoinsAccountHandleStub(first, "s1", "cohort-1", true, new BigDecimal("10.00")));
        when(repository.sumAmountByAccount(first)).thenReturn(new BigDecimal("10.00"));

        CohortReconciliationReport report = service.reconcileCohort("cohort-1", 200);

        assertEquals(1, report.results().size());
        assertTrue(report.results().get(0).isConsistent());
        assertTrue(report.failures().isEmpty());
        verify(accountPort).lockById(first);
    }
}
