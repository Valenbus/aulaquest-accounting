package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReconciliationSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesCohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationStatus;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerSums;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationServiceImpl;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * La conciliacion lee cada lote en dos consultas (HU107) y solo confirma con lock
 * lo que no cuadra. Estos casos fijan que la lectura rapida nunca decide una
 * alerta: una cuenta en discrepancia, o que falta en la lectura, se vuelve a
 * conciliar con reconcileAccount, y si la lectura del lote falla el lote sigue
 * por cuenta. LivesReconciliationIntegrationTest prueba las consultas contra MySQL.
 */
class LivesReconciliationBatchReadTest {

    private static final String COHORT = "crs-21";
    private static final int BATCH = 3;

    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final LivesLedgerRepository ledger = mock(LivesLedgerRepository.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private final LivesReconciliationServiceImpl service = new LivesReconciliationServiceImpl(accounts, ledger,
            mock(PlatformTransactionManager.class), new LivesReconciliationMetrics(registry),
            mock(AccountIdentityProvider.class), mock(AuditLogger.class));

    private static AccountReconciliationSnapshot snapshot(UUID accountId, int currentLives, int totalLivesLost) {
        return new AccountReconciliationSnapshot(accountId, "stu-" + accountId, COHORT, BigDecimal.ZERO,
                currentLives, totalLivesLost);
    }

    /** Lo que ve la conciliacion con lock: la cuenta guardada y su ledger, por cuenta. */
    private void lockedRead(UUID accountId, int currentLives, long ledgerLives) {
        StudentAccount account = mock(StudentAccount.class);
        when(account.getCurrentLives()).thenReturn(currentLives);
        when(account.getTotalLivesLost()).thenReturn(0);
        when(account.getKey()).thenReturn(new AccountKey("stu-" + accountId, COHORT));
        when(accounts.lockById(accountId)).thenReturn(account);
        when(ledger.sumQuantity(accountId)).thenReturn(ledgerLives);
        when(ledger.sumNetLivesLost(accountId)).thenReturn(0L);
        when(ledger.existsInitialCredit(accountId)).thenReturn(true);
    }

    private double discrepancyAlerts() {
        return registry.get(LivesReconciliationMetrics.DISCREPANCIES).tag("result", "discrepancy").counter().count();
    }

    @Test
    @DisplayName("La corrida nocturna lee todas las organizaciones como trabajo global (#590)")
    void theNightlyRunReadsEveryOrganizationAsGlobalWork() {
        UUID account = UUID.randomUUID();
        List<UUID> page = List.of(account);
        AtomicBoolean idsReadAsGlobal = new AtomicBoolean();
        AtomicBoolean snapshotsReadAsGlobal = new AtomicBoolean();
        when(accounts.findAccountIds(null, BATCH)).thenAnswer(invocation -> {
            idsReadAsGlobal.set(OrganizationContext.isGlobal());
            return page;
        });
        when(accounts.findReconciliationSnapshots(page)).thenAnswer(invocation -> {
            snapshotsReadAsGlobal.set(OrganizationContext.isGlobal());
            return List.of(snapshot(account, 3, 0));
        });
        when(ledger.reconciliationSums(page)).thenReturn(Map.of(account, new LivesLedgerSums(3, 0, true)));

        service.reconcileAll(BATCH);

        assertTrue(idsReadAsGlobal.get());
        assertTrue(snapshotsReadAsGlobal.get());
        assertFalse(OrganizationContext.isGlobal(), "the scope closes with the run");
    }

    @Test
    @DisplayName("Las cuentas que cuadran en la lectura del lote no se bloquean ni se vuelven a leer")
    void consistentAccountsAreNotLocked() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        List<UUID> page = List.of(first, second);
        when(accounts.findAccountIds(null, BATCH)).thenReturn(page);
        when(accounts.findReconciliationSnapshots(page)).thenReturn(List.of(snapshot(first, 3, 0),
                snapshot(second, 2, 1)));
        when(ledger.reconciliationSums(page)).thenReturn(Map.of(first, new LivesLedgerSums(3, 0, true),
                second, new LivesLedgerSums(2, 1, true)));

        LivesReconciliationRunSummary summary = service.reconcileAll(BATCH);

        assertEquals(2, summary.consistentAccounts());
        verify(accounts, never()).lockById(any());
        verify(ledger, never()).sumQuantity(any());
    }

    @Test
    @DisplayName("Una discrepancia de la lectura del lote se confirma con lock y deja una sola alerta")
    void discrepancyIsConfirmedUnderLock() {
        UUID tampered = UUID.randomUUID();
        List<UUID> page = List.of(tampered);
        when(accounts.findAccountIds(null, BATCH)).thenReturn(page);
        when(accounts.findReconciliationSnapshots(page)).thenReturn(List.of(snapshot(tampered, 4, 0)));
        when(ledger.reconciliationSums(page)).thenReturn(Map.of(tampered, new LivesLedgerSums(3, 0, true)));
        lockedRead(tampered, 4, 3);

        List<LogCapture.Line> warnings;
        LivesReconciliationRunSummary summary;
        try (LogCapture log = LogCapture.start(LivesReconciliationServiceImpl.class, Level.WARN)) {
            summary = service.reconcileAll(BATCH);
            warnings = log.lines(Level.WARN);
        }

        assertEquals(1, summary.discrepancyAccounts());
        assertEquals(List.of(tampered), summary.flaggedAccountIds());
        verify(accounts).lockById(tampered);
        assertEquals(1, warnings.size(), "only the locked read alerts");
        assertTrue(warnings.get(0).message().startsWith("LIVES_RECONCILIATION_DISCREPANCY account=" + tampered),
                warnings.get(0).message());
        assertEquals(1.0, discrepancyAlerts());
    }

    @Test
    @DisplayName("Si una escritura cayo entre las dos lecturas, la lectura con lock la descarta y no alerta")
    void falseMismatchBetweenReadsIsDiscarded() {
        UUID busy = UUID.randomUUID();
        List<UUID> page = List.of(busy);
        when(accounts.findAccountIds(null, BATCH)).thenReturn(page);
        // La cuenta se leyo antes de una compra y el ledger despues: no cuadran.
        when(accounts.findReconciliationSnapshots(page)).thenReturn(List.of(snapshot(busy, 3, 0)));
        when(ledger.reconciliationSums(page)).thenReturn(Map.of(busy, new LivesLedgerSums(4, 0, true)));
        lockedRead(busy, 4, 4);

        List<LogCapture.Line> warnings;
        LivesReconciliationRunSummary summary;
        try (LogCapture log = LogCapture.start(LivesReconciliationServiceImpl.class, Level.WARN)) {
            summary = service.reconcileAll(BATCH);
            warnings = log.lines(Level.WARN);
        }

        assertEquals(1, summary.consistentAccounts());
        assertEquals(List.of(), summary.flaggedAccountIds());
        assertEquals(List.of(), warnings, "a mismatch that the lock does not confirm is not an alert");
        assertEquals(0.0, discrepancyAlerts());
    }

    @Test
    @DisplayName("Una cuenta que no aparece en la lectura del lote se concilia por su camino con lock")
    void accountMissingFromTheBatchReadIsReconciledAlone() {
        UUID read = UUID.randomUUID();
        UUID missing = UUID.randomUUID();
        List<UUID> page = List.of(read, missing);
        when(accounts.findAccountIdsByCohort(COHORT, null, BATCH)).thenReturn(page);
        when(accounts.findReconciliationSnapshots(page)).thenReturn(List.of(snapshot(read, 3, 0)));
        when(ledger.reconciliationSums(page)).thenReturn(Map.of(read, new LivesLedgerSums(3, 0, true)));
        lockedRead(missing, 3, 3);

        LivesCohortReconciliationReport report = service.reconcileCohort(COHORT, BATCH);

        assertEquals(List.of(read, missing), report.results().stream().map(result -> result.accountId()).toList(),
                "the report keeps the cursor order");
        assertEquals(LivesReconciliationStatus.CONSISTENT, report.results().get(1).status());
        verify(accounts).lockById(missing);
        verify(accounts, never()).lockById(read);
    }

    @Test
    @DisplayName("Si falla la lectura del lote, el lote sigue de a una cuenta y una ilegible queda no concluyente")
    void batchReadFailureFallsBackToOneByOne() {
        UUID healthy = UUID.randomUUID();
        UUID broken = UUID.randomUUID();
        List<UUID> page = List.of(healthy, broken);
        when(accounts.findAccountIds(null, BATCH)).thenReturn(page);
        when(accounts.findReconciliationSnapshots(page))
                .thenThrow(new DataAccessResourceFailureException("connection reset"));
        lockedRead(healthy, 3, 3);
        when(accounts.lockById(broken)).thenThrow(new DataAccessResourceFailureException("connection reset"));

        LivesReconciliationRunSummary summary = service.reconcileAll(BATCH);

        assertEquals(2, summary.checkedAccounts(), "the failure does not cut the run short");
        assertEquals(1, summary.consistentAccounts());
        assertEquals(1, summary.inconclusiveAccounts());
        assertEquals(List.of(broken), summary.flaggedAccountIds());
    }
}
