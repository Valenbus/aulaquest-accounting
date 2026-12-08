package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

/** Names and tags are the Grafana contract: change them on purpose. */
class ChallengeLiquidationMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ChallengeLiquidationMetrics metrics = new ChallengeLiquidationMetrics(registry);

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("the counter is named accounting.challenges.liquidation with the result and reason tags only")
    void nameAndTags() {
        metrics.applied(ChallengeLiquidationMetrics.Result.APPROVED);

        assertEquals("accounting.challenges.liquidation", ChallengeLiquidationMetrics.LIQUIDATION);
        var counter = registry.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "approved")
                .tag("reason", "none").counter();
        assertEquals(1, counter.count());
        assertEquals(2, counter.getId().getTags().size());
    }

    @Test
    @DisplayName("every result that is not a rejection exists at 0 with reason none; rejections do not")
    void registersTheAppliedResultsAtZero() {
        for (String result : List.of("approved", "disapproved", "recovered", "recovery_failed", "aborted",
                "reversed", "adjusted")) {
            assertEquals(0, registry.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", result)
                    .tag("reason", "none").counter().count(), result);
        }
        assertEquals(7, registry.get(ChallengeLiquidationMetrics.LIQUIDATION).counters().size());
        assertNull(registry.find(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "rejected").counter());
    }

    @Test
    @DisplayName("every result of a closure that was not rejected counts with reason none")
    void everyAppliedResult() {
        for (ChallengeLiquidationMetrics.Result result : ChallengeLiquidationMetrics.Result.values()) {
            if (result != ChallengeLiquidationMetrics.Result.REJECTED) {
                metrics.applied(result);
            }
        }

        for (String result : List.of("approved", "disapproved", "recovered", "recovery_failed", "aborted")) {
            assertEquals(1, registry.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", result)
                    .tag("reason", "none").counter().count(), result);
        }
        assertNull(registry.find(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "rejected").counter());
    }

    @Test
    @DisplayName("without a transaction a rejection counts right away with its reason in lowercase")
    void rejected() {
        metrics.rejected("LIFE_HOLD_INVALID_STATE");
        metrics.rejected("LIFE_HOLD_INVALID_STATE");
        metrics.rejected("ATTEMPT_ALREADY_SETTLED");

        assertEquals(2, registry.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "rejected")
                .tag("reason", "life_hold_invalid_state").counter().count());
        assertEquals(1, registry.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "rejected")
                .tag("reason", "attempt_already_settled").counter().count());
    }

    @Test
    @DisplayName("inside a transaction a closure counts only after the commit")
    void appliedWaitsForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        metrics.applied(ChallengeLiquidationMetrics.Result.DISAPPROVED);

        assertEquals(0, registry.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "disapproved")
                .counter().count());
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertEquals(1, registry.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "disapproved")
                .counter().count());
    }

    @Test
    @DisplayName("inside a transaction a rejection counts only after the commit, and never on a rollback")
    void rejectedWaitsForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        metrics.rejected("ACCOUNT_INACTIVE");

        assertNull(registry.find(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "rejected").counter());
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertEquals(1, registry.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "rejected")
                .tag("reason", "account_inactive").counter().count());
    }

    @Test
    @DisplayName("a failure to count after the commit does not propagate")
    void aFailureToCountDoesNotPropagate() {
        // A registry that cannot create the counter: the mock returns nothing to increment.
        ChallengeLiquidationMetrics broken = new ChallengeLiquidationMetrics(mock(MeterRegistry.class));
        TransactionSynchronizationManager.initSynchronization();

        broken.applied(ChallengeLiquidationMetrics.Result.APPROVED);

        assertDoesNotThrow(() -> TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit));
    }

    @Test
    @DisplayName("inside a transaction that rolls back a closure is never counted")
    void appliedIsLostOnRollback() {
        TransactionSynchronizationManager.initSynchronization();

        metrics.applied(ChallengeLiquidationMetrics.Result.ABORTED);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertEquals(0, registry.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "aborted")
                .counter().count());
    }
}
