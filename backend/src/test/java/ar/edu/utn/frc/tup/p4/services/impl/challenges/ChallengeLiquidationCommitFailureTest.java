package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAbortCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeInvalidPayloadCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryLateClosureService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.lives.LifeCreditService;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A failed commit must leave no audit line and no metric. The audit line and
 * the counter wait for the commit, so the manager here keeps the transaction
 * synchronization active and fires afterCommit only when the commit succeeds,
 * as Spring does. A plain mock manager would write both right away.
 */
class ChallengeLiquidationCommitFailureTest {
private final ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService lifeOutcomeService = org.mockito.Mockito.mock(
            ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService.class,
            inv -> inv.getMethod().getReturnType() == ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot.class
                    ? ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot.notSettled() : null);


    private static final String EVENT_ID = "evt-1";
    private static final String PRODUCER = "challenge-engine-test";
    private static final String REJECTED = "LIQUIDATION_REJECTED";
    private static final String APPLIED = "LIQUIDATION_APPLIED";

    private final ProcessedEventRepository idempotencyPort = mock(ProcessedEventRepository.class);
    private final AccountAccessService accountAccessService = mock(AccountAccessService.class);
    private final LifeHoldTransactionService lifeHoldTransactionService = mock(LifeHoldTransactionService.class);
    private final OutboxEventPort outboxEventPort = mock(OutboxEventPort.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final SyncTransactionManager transactionManager = new SyncTransactionManager();

    private ChallengeResolutionServiceImpl service;

    @BeforeEach
    void setUp() {
        InventoryItemService inventoryItemService = mock(InventoryItemService.class);
        AuditLogger auditLogger = new AuditLogger();
        ChallengeClosureTransactions transactions = new ChallengeClosureTransactions(idempotencyPort,
                accountAccessService, transactionManager);
        ChallengeSettlementService settlementService = mock(ChallengeSettlementService.class);
        ChallengeLiquidationReporter reporter = new ChallengeLiquidationReporter(outboxEventPort,
                new MappersConfig().objectMapper(), auditLogger, new ChallengeLiquidationMetrics(meters));
        service = new ChallengeResolutionServiceImpl(
                new ChallengeLiquidationFlow(transactions, settlementService,
                        new ChallengeAttemptSettler(mock(CoinsCreditService.class), lifeHoldTransactionService,
                                inventoryItemService, mock(LifeCreditService.class),
                                new ChallengeFlagAuditor(auditLogger), auditLogger,
                                mock(InventoryLateClosureService.class)),
                        reporter, lifeOutcomeService),
                new ChallengeAbortFlow(transactions, settlementService, lifeHoldTransactionService,
                        inventoryItemService, reporter, lifeOutcomeService),
                new ChallengeReversalFlow(transactions, mock(ChallengeAttemptReverser.class), reporter),
                new ChallengeRectificationFlow(transactions, mock(ChallengeResultRectifier.class), reporter));
        when(lifeHoldTransactionService.resolveLifeHold(any(), any(), any(), any()))
                .thenReturn(mock(LifeHoldEntity.class));
    }

    // Spring cleans up by itself; this keeps the thread clean if a test dies midway.
    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void aRejectionWhoseCommitFailsLeavesNoAuditLineAndNoMetric() {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        accountIsMissing();
        transactionManager.failCommitWith(new IllegalStateException("connection lost"));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThatThrownBy(() -> service.resolveAttempt(approvedAttempt()))
                    .isInstanceOf(IllegalStateException.class).hasMessage("connection lost");

            assertThat(audit.lines(REJECTED)).isEmpty();
        }
        assertThat(counted("rejected")).isZero();
        // The rejection transaction did try to commit.
        assertThat(transactionManager.commitAttempts()).isEqualTo(1);
        // The row was appended inside the transaction: the failed commit is what
        // rolls it back. The real rollback is covered by the MySQL tests.
        verify(outboxEventPort).append(any());
    }

    @Test
    void aRejectionAuditLineAppearsOnlyAfterTheCommit() {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        accountIsMissing();

        auditAndMetricWaitForTheCommit(REJECTED, "rejected", () -> service.resolveAttempt(approvedAttempt()));
    }

    @Test
    void anAppliedAuditLineAppearsOnlyAfterTheCommit() {
        accountWithHold();

        auditAndMetricWaitForTheCommit(APPLIED, "approved", () -> service.resolveAttempt(approvedAttempt()));
    }

    @Test
    void aClosureWhoseCommitFailsLeavesNoAppliedLineAndNoMetric() {
        accountWithHold();
        transactionManager.failCommitWith(new IllegalStateException("connection lost"));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            // A technical failure: it is not translated into a rejection.
            assertThatThrownBy(() -> service.resolveAttempt(approvedAttempt()))
                    .isInstanceOf(IllegalStateException.class).hasMessage("connection lost");

            assertThat(audit.lines(APPLIED)).isEmpty();
            assertThat(audit.lines(REJECTED)).isEmpty();
        }
        assertThat(counted("approved")).isZero();
        assertThat(counted("rejected")).isZero();
        ArgumentCaptor<OutboxMessage> appended = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxEventPort).append(appended.capture());
        assertThat(appended.getAllValues()).extracting(OutboxMessage::getEventType).containsExactly(APPLIED);
    }

    @Test
    void aRejectionResolvedByAnotherDeliveryLeavesNoAuditLineNoMetricAndNoEvent() {
        // 1 for the attempt, 0 for the rejection transaction: another delivery got there first.
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1, 0);
        accountIsMissing();

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(approvedAttempt());

            assertThat(audit.lines(REJECTED)).isEmpty();
        }
        assertThat(counted("rejected")).isZero();
        verify(outboxEventPort, never()).append(any());
        // The rejection transaction did commit, with nothing written.
        assertThat(transactionManager.commitAttempts()).isEqualTo(1);
    }

    @Test
    void anAbortRejectionWhoseCommitFailsLeavesNoAuditLineAndNoMetric() {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        accountIsMissing();
        transactionManager.failCommitWith(new IllegalStateException("connection lost"));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThatThrownBy(() -> service.resolveAbortedAttempt(abortCommand()))
                    .isInstanceOf(IllegalStateException.class).hasMessage("connection lost");

            assertThat(audit.lines(REJECTED)).isEmpty();
        }
        assertThat(counted("rejected")).isZero();
        // Only the rejection transaction commits: the abort one rolled back.
        assertThat(transactionManager.commitAttempts()).isEqualTo(1);
        assertThat(appendedRejection().getPayload()).contains("ACCOUNT_NOT_FOUND");
    }

    @Test
    void anAbortRejectionAuditLineAppearsOnlyAfterTheCommit() {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        accountIsMissing();

        auditAndMetricWaitForTheCommit(REJECTED, "rejected", () -> service.resolveAbortedAttempt(abortCommand()));
        // Both transactions register the closure as an abort, not as a completion.
        verify(idempotencyPort, times(2)).registerIfAbsent(EVENT_ID, "CHALLENGE_ABORTED", PRODUCER);
    }

    @Test
    void anInvalidPayloadRejectionWhoseCommitFailsLeavesNoAuditLineAndNoMetric() {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        transactionManager.failCommitWith(new IllegalStateException("connection lost"));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThatThrownBy(() -> service.rejectInvalidPayload(invalidPayloadCommand()))
                    .isInstanceOf(IllegalStateException.class).hasMessage("connection lost");

            assertThat(audit.lines(REJECTED)).isEmpty();
        }
        assertThat(counted("rejected")).isZero();
        assertThat(transactionManager.commitAttempts()).isEqualTo(1);
        assertThat(appendedRejection().getPayload()).contains("INVALID_PAYLOAD").contains("resources");
    }

    @Test
    void anInvalidPayloadRejectionAuditLineAppearsOnlyAfterTheCommit() {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);

        auditAndMetricWaitForTheCommit(REJECTED, "rejected",
                () -> service.rejectInvalidPayload(invalidPayloadCommand()));
        verify(idempotencyPort).registerIfAbsent(EVENT_ID, "CHALLENGE_COMPLETED", PRODUCER);
    }

    // The one row written inside the rejection transaction, and it is a rejection.
    private OutboxMessage appendedRejection() {
        ArgumentCaptor<OutboxMessage> appended = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxEventPort).append(appended.capture());
        assertThat(appended.getValue().getEventType()).isEqualTo(REJECTED);
        return appended.getValue();
    }

    // Inside the commit there is no line and no count yet; afterwards, exactly one.
    private void auditAndMetricWaitForTheCommit(String auditLine, String result, Runnable closure) {
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            int[] linesInsideCommit = new int[1];
            double[] countedInsideCommit = new double[1];
            transactionManager.beforeCommitReturns(() -> {
                linesInsideCommit[0] = audit.lines(auditLine).size();
                countedInsideCommit[0] = counted(result);
            });

            closure.run();

            assertThat(linesInsideCommit[0]).isZero();
            assertThat(countedInsideCommit[0]).isZero();
            assertThat(audit.lines(auditLine)).hasSize(1);
        }
        assertThat(counted(result)).isEqualTo(1.0);
    }

    private void accountIsMissing() {
        when(accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1")))
                .thenThrow(new AccountNotFoundException("stu-1", "crs-1"));
    }

    private void accountWithHold() {
        UUID accountId = accountIsLocked();
        when(lifeHoldTransactionService.findLifeHold(accountId, "chl-1"))
                .thenReturn(Optional.of(LifeHoldEntity.open(UUID.randomUUID(), accountId, "stu-1", "crs-1",
                        "chl-1", "00000000-0000-0000-0000-000000000000")));
    }

    private UUID accountIsLocked() {
        UUID accountId = UUID.randomUUID();
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1"))).thenReturn(account);
        return accountId;
    }

    // By value, so the test survives a metric that starts registering at 0.
    private double counted(String result) {
        return meters.find(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", result).counters().stream()
                .mapToDouble(Counter::count).sum();
    }

    private static ChallengeAttemptCommand approvedAttempt() {
        return new ChallengeAttemptCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1", "chl-1", ChallengeType.NORMAL,
                AttemptStatus.APPROVED, new BigDecimal("100.00"), false, List.of(), false, List.of(), BigDecimal.ZERO, false);
    }

    private static ChallengeAbortCommand abortCommand() {
        return new ChallengeAbortCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1", "chl-1");
    }

    private static ChallengeInvalidPayloadCommand invalidPayloadCommand() {
        return new ChallengeInvalidPayloadCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1", "chl-1",
                List.of("resources"));
    }

    /**
     * Transaction manager with the synchronization on, whose commit can fail.
     * Spring fires afterCommit only when doCommit returns, like the real ones.
     */
    private static final class SyncTransactionManager extends AbstractPlatformTransactionManager {

        private RuntimeException commitFailure;
        private Runnable beforeCommitReturns = () -> { };
        private int commitAttempts;

        SyncTransactionManager() {
            setTransactionSynchronization(SYNCHRONIZATION_ALWAYS);
        }

        void failCommitWith(RuntimeException failure) {
            this.commitFailure = failure;
        }

        void beforeCommitReturns(Runnable hook) {
            this.beforeCommitReturns = hook;
        }

        int commitAttempts() {
            return commitAttempts;
        }

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            // Nothing to open: there is no database behind.
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            commitAttempts++;
            beforeCommitReturns.run();
            if (commitFailure != null) {
                throw commitFailure;
            }
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            // Nothing to undo: there is no database behind.
        }
    }
}
