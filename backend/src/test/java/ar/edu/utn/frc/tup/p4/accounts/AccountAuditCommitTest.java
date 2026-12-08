package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics.Action;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleResult;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Commit timing of the account audit lines and the lifecycle metric, inside a
 * real Spring transaction (TransactionTemplate) instead of hand-made
 * synchronizations: what record defers, what recordNow writes anyway.
 */
class AccountAuditCommitTest {
    private final TransactionTemplate transaction = new TransactionTemplate(new InMemoryTransactionManager());
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AccountLifecycleMetrics metrics = new AccountLifecycleMetrics(registry);
    private final AccountLifecycleAudit lifecycleAudit = new AccountLifecycleAudit(new AuditLogger());
    private final AccountQueryAudit queryAudit = new AccountQueryAudit(new AuditLogger());
    private final AuthenticatedActor actor = new AuthenticatedActor("admin-id", Set.of("ADMIN"));
    private final AccountKey key = new AccountKey("student", "cohort");
    private StudentAccount account;

    @BeforeEach
    void setUp() {
        account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(UUID.randomUUID());
        when(account.getEnrollmentId()).thenReturn("enrollment");
    }

    @Test
    void lifecycleLineAndCountWaitForTheCommit() {
        try (AuditLogCapture capture = AuditLogCapture.start()) {
            transaction.executeWithoutResult(status -> {
                lifecycleAudit.created(account, "event-1", "courses", 3);
                metrics.processed(Action.ENROLL, AccountLifecycleResult.CREATED);

                assertTrue(capture.lines(AccountLifecycleAudit.ACCOUNT_CREATED).isEmpty());
                assertEquals(0, created());
            });

            assertEquals(1, capture.lines(AccountLifecycleAudit.ACCOUNT_CREATED).size());
            assertEquals(1, created());
        }
    }

    @Test
    void rolledBackLifecycleChangeLeavesNoLineAndNoCount() {
        try (AuditLogCapture capture = AuditLogCapture.start()) {
            transaction.executeWithoutResult(status -> {
                lifecycleAudit.created(account, "event-1", "courses", 3);
                metrics.processed(Action.ENROLL, AccountLifecycleResult.CREATED);
                status.setRollbackOnly();
            });

            assertTrue(capture.lines(AccountLifecycleAudit.ACCOUNT_CREATED).isEmpty());
            assertEquals(0, created());
        }
    }

    @Test
    void successfulStaffQueryWaitsForTheCommit() {
        try (AuditLogCapture capture = AuditLogCapture.start()) {
            transaction.executeWithoutResult(status -> {
                queryAudit.succeeded(actor, key);

                assertTrue(capture.lines(AccountQueryAudit.ACCOUNT_QUERY).isEmpty());
            });

            assertEquals(1, capture.lines(AccountQueryAudit.ACCOUNT_QUERY).size());
        }
    }

    @Test
    void rejectedStaffQuerySurvivesTheRollback() {
        try (AuditLogCapture capture = AuditLogCapture.start()) {
            transaction.executeWithoutResult(status -> {
                queryAudit.rejected(actor, key, AccountAccessDeniedException.Reason.FORBIDDEN);
                status.setRollbackOnly();
            });

            assertEquals(1, capture.lines(AccountQueryAudit.ACCOUNT_QUERY).size());
        }
    }

    private double created() {
        return registry.get(AccountLifecycleMetrics.LIFECYCLE)
                .tag("action", "enroll").tag("result", "created").counter().count();
    }

    /** A real transaction lifecycle (begin, synchronizations, commit or rollback) without a database. */
    private static final class InMemoryTransactionManager extends AbstractPlatformTransactionManager {
        private static final long serialVersionUID = 1L;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            // Nothing to open.
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            // Nothing to write.
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            // Nothing to undo.
        }
    }
}
