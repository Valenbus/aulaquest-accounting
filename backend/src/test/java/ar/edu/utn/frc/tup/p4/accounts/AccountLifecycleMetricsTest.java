package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics.Action;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Name, tags and commit timing of accounting.accounts.lifecycle: the contract with Grafana. */
class AccountLifecycleMetricsTest {
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AccountLifecycleMetrics metrics = new AccountLifecycleMetrics(registry);

    @AfterEach
    void clearTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    @DisplayName("name and tags are the contract with the dashboard")
    void nameAndTags() {
        metrics.processed(Action.ENROLL, AccountLifecycleResult.CREATED);

        assertEquals("accounting.accounts.lifecycle", AccountLifecycleMetrics.LIFECYCLE);
        assertEquals(1, count("enroll", "created"));
        Set<String> keys = registry.get(AccountLifecycleMetrics.LIFECYCLE).counters().iterator().next()
                .getId().getTags().stream().map(Tag::getKey).collect(Collectors.toSet());
        assertEquals(Set.of("action", "result"), keys);
    }

    @Test
    @DisplayName("every valid action and result starts at zero")
    void validCombinationsStartAtZero() {
        Set<String> series = registry.get(AccountLifecycleMetrics.LIFECYCLE).counters().stream()
                .map(counter -> counter.getId().getTag("action") + ":" + counter.getId().getTag("result"))
                .collect(Collectors.toSet());

        assertEquals(Set.of("enroll:created", "enroll:reactivated", "enroll:already_active",
                "enroll:already_processed", "unenroll:deactivated", "unenroll:already_inactive",
                "unenroll:already_archived", "unenroll:already_processed", "archive:archived"), series);
        registry.get(AccountLifecycleMetrics.LIFECYCLE).counters()
                .forEach(counter -> assertEquals(0, counter.count()));
    }

    @Test
    @DisplayName("inside a transaction an event counts only after the commit")
    void waitsForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        metrics.processed(Action.UNENROLL, AccountLifecycleResult.DEACTIVATED);

        assertEquals(0, count("unenroll", "deactivated"));
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertEquals(1, count("unenroll", "deactivated"));
    }

    @Test
    @DisplayName("inside a transaction that rolls back an event is never counted")
    void lostOnRollback() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        metrics.processed(Action.ARCHIVE, AccountLifecycleResult.ARCHIVED);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertEquals(0, count("archive", "archived"));
    }

    @Test
    @DisplayName("a registry failure after the commit never reaches the caller")
    void registryFailureDoesNotThrow() {
        AtomicBoolean down = new AtomicBoolean();
        AccountLifecycleMetrics failing = new AccountLifecycleMetrics(new SimpleMeterRegistry() {
            @Override
            protected Counter newCounter(Meter.Id id) {
                if (down.get()) {
                    throw new IllegalStateException("registry down");
                }
                return super.newCounter(id);
            }
        });
        down.set(true);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        // Una serie que no se registro al arrancar: el registro la tiene que crear y falla.
        failing.processed(Action.ARCHIVE, AccountLifecycleResult.ALREADY_ARCHIVED);

        assertDoesNotThrow(() -> TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit));
    }

    private double count(String action, String result) {
        Counter counter = registry.get(AccountLifecycleMetrics.LIFECYCLE)
                .tag("action", action).tag("result", result).counter();
        return counter.count();
    }

    @Test
    @DisplayName("archive failures and pending cohorts exist at 0 and have no tags (#511, COIN-04)")
    void archiveFailuresAndPendingCohorts() {
        assertEquals("accounting.accounts.archive.failures", AccountLifecycleMetrics.ARCHIVE_FAILURES);
        assertEquals("accounting.accounts.archive.pending.cohorts", AccountLifecycleMetrics.ARCHIVE_PENDING_COHORTS);
        assertEquals(0, registry.get(AccountLifecycleMetrics.ARCHIVE_FAILURES).counter().count());
        assertEquals(0, registry.get(AccountLifecycleMetrics.ARCHIVE_PENDING_COHORTS).gauge().value());

        metrics.archiveFailed();
        metrics.archiveFailed();
        metrics.pendingArchives(3);

        assertEquals(2, registry.get(AccountLifecycleMetrics.ARCHIVE_FAILURES).counter().count());
        assertEquals(3, registry.get(AccountLifecycleMetrics.ARCHIVE_PENDING_COHORTS).gauge().value());
        assertEquals(0, registry.get(AccountLifecycleMetrics.ARCHIVE_FAILURES).counter().getId().getTags().size());
    }
}
