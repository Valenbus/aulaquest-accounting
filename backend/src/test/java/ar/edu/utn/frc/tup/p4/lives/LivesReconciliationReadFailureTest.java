package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.AccountingResultCode;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesCohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationResult;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationStatus;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationServiceImpl;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Una cuenta que no se puede leer durante la conciliacion. LivesReconciliationIntegrationTest
 * cubre los diagnosticos contra MySQL; aca se fuerza el fallo de lectura, que contra
 * una base real no se puede provocar sin romperla para todos los tests.
 */
class LivesReconciliationReadFailureTest {

    private static final String COHORT = "crs-14";
    private static final int BATCH = 2;

    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final LivesLedgerRepository ledger = mock(LivesLedgerRepository.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private final LivesReconciliationServiceImpl service = new LivesReconciliationServiceImpl(accounts, ledger,
            mock(PlatformTransactionManager.class), new LivesReconciliationMetrics(registry),
            mock(AccountIdentityProvider.class), mock(AuditLogger.class));

    /** Cuenta consistente: 3 vidas y 0 perdidas, igual que su ledger. */
    private void consistent(UUID accountId) {
        StudentAccount account = mock(StudentAccount.class);
        when(account.getCurrentLives()).thenReturn(3);
        when(account.getTotalLivesLost()).thenReturn(0);
        when(account.getKey()).thenReturn(new AccountKey("stu-" + accountId, COHORT));
        when(accounts.lockById(accountId)).thenReturn(account);
        when(ledger.sumQuantity(accountId)).thenReturn(3L);
        when(ledger.sumNetLivesLost(accountId)).thenReturn(0L);
        when(ledger.existsInitialCredit(accountId)).thenReturn(true);
    }

    private double inconclusiveAlerts() {
        return registry.get(LivesReconciliationMetrics.DISCREPANCIES).tag("result", "inconclusive").counter().count();
    }

    @Test
    @DisplayName("Si una cuenta no se puede leer, la corrida sigue con las demas y la deja no concluyente, no en discrepancia")
    void readFailureIsInconclusiveAndTheRunGoesOn() {
        UUID first = UUID.randomUUID();
        UUID broken = UUID.randomUUID();
        UUID last = UUID.randomUUID();
        consistent(first);
        consistent(last);
        when(accounts.lockById(broken)).thenThrow(new DataAccessResourceFailureException("connection reset"));
        when(accounts.findAccountIds(null, BATCH)).thenReturn(List.of(first, broken));
        when(accounts.findAccountIds(broken, BATCH)).thenReturn(List.of(last));

        LivesReconciliationRunSummary summary = service.reconcileAll(BATCH);

        assertEquals(3, summary.checkedAccounts(), "the failure does not cut the run short");
        assertEquals(2, summary.consistentAccounts());
        assertEquals(0, summary.discrepancyAccounts(), "a read failure is not evidence of a wrong balance");
        assertEquals(1, summary.inconclusiveAccounts());
        assertEquals(List.of(broken), summary.flaggedAccountIds());
        assertEquals(1.0, inconclusiveAlerts());
    }

    @Test
    @DisplayName("En el reporte de una cohorte, la cuenta que fallo aparece sin valores y con el motivo")
    void cohortReportShowsTheFailedAccountWithoutValues() {
        UUID broken = UUID.randomUUID();
        when(accounts.findAccountIdsByCohort(COHORT, null, BATCH)).thenReturn(List.of(broken));
        when(accounts.lockById(broken)).thenThrow(new IllegalStateException("account row is locked by a dump"));

        LivesCohortReconciliationReport report = service.reconcileCohort(COHORT, BATCH);

        assertEquals(1, report.results().size());
        LivesReconciliationResult result = report.results().get(0);
        assertEquals(broken, result.accountId());
        assertEquals(LivesReconciliationStatus.INCONCLUSIVE, result.status());
        assertEquals("Read failure: account row is locked by a dump", result.detail());
        assertEquals(AccountingResultCode.ACCOUNTING_RECONCILIATION_FAILED, result.code());
        assertNull(result.observedCurrentLives(), "nothing was read, so no value is invented");
        assertNull(result.reconstructedCurrentLives());
        assertNull(result.observedTotalLivesLost());
        assertNull(result.reconstructedTotalLivesLost());
    }

    @Test
    @DisplayName("El fallo de lectura deja la misma alerta WARN que una discrepancia, con su etiqueta propia")
    void readFailureLeavesTheWarnAlert() {
        UUID broken = UUID.randomUUID();
        when(accounts.findAccountIds(null, BATCH)).thenReturn(List.of(broken));
        when(accounts.lockById(broken)).thenThrow(new DataAccessResourceFailureException("connection reset"));

        List<LogCapture.Line> lines;
        try (LogCapture log = LogCapture.start(LivesReconciliationServiceImpl.class, Level.WARN)) {
            service.reconcileAll(BATCH);
            lines = log.lines(Level.WARN);
        }

        assertEquals(1, lines.size());
        String message = lines.get(0).message();
        assertTrue(message.startsWith("LIVES_RECONCILIATION_INCONCLUSIVE account=" + broken), message);
        assertTrue(message.contains("detail=\"Read failure: connection reset\""), message);
    }
}
