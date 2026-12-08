package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * How each closure of Motor ended, exposed at /actuator/prometheus. Name
 * accounting.challenges.liquidation and low-cardinality tags (platform
 * convention): never an account, student, event or challenge id.
 */
@Slf4j
@Component
public class ChallengeLiquidationMetrics {

    /** Closures of Motor by result and reason. */
    public static final String LIQUIDATION = "accounting.challenges.liquidation";

    /** Reason tag of a closure that was not rejected. */
    static final String NO_REASON = "none";

    /** How one closure ended. */
    public enum Result {
        /** An approved attempt was settled. */
        APPROVED,
        /** A disapproved attempt was settled. */
        DISAPPROVED,
        /** A recovery challenge was approved and gave a life back. */
        RECOVERED,
        /** A recovery challenge was disapproved: nothing changed. */
        RECOVERY_FAILED,
        /** An attempt was aborted and its reservations released. */
        ABORTED,
        /** The closure was refused for a business reason. */
        REJECTED,
        /** A settled attempt was reversed. */
        REVERSED,
        /** The reversal of a settled attempt was refused for a business reason. */
        REVERSAL_REJECTED,
        /** The rectification of a settled attempt was applied. */
        ADJUSTED,
        /** The rectification of a settled attempt was refused for a business reason. */
        ADJUSTMENT_REJECTED
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /**
     * Registers at 0 every result that is not a rejection, with reason none:
     * without the series, increase() misses the first closure of each pod. A
     * rejection is created on first use, because its reasons are not a fixed
     * set of this class.
     * @param meterRegistry Micrometer registry of the application
     */
    public ChallengeLiquidationMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        for (Result result : Result.values()) {
            if (!isRejection(result)) {
                counter(result, NO_REASON);
            }
        }
    }

    private static boolean isRejection(Result result) {
        return result == Result.REJECTED || result == Result.REVERSAL_REJECTED
                || result == Result.ADJUSTMENT_REJECTED;
    }

    /**
     * Counts a closure once its transaction commits: if a later step
     * fails everything rolls back and is retried, so counting right away
     * would add a closure that never happened. Without a transaction it
     * counts right away.
     * @param result how the closure ended, never REJECTED
     */
    void applied(Result result) {
        afterCommit(result, NO_REASON);
    }

    /**
     * Counts a rejected closure once the transaction that publishes it
     * commits: if that one fails, the message is retried.
     * @param reason reason of the rejection
     */
    void rejected(String reason) {
        afterCommit(Result.REJECTED, reason.toLowerCase(Locale.ROOT));
    }

    /**
     * Counts a rejected reversal once the transaction that publishes it commits.
     * @param reason reason of the rejection
     */
    void reversalRejected(String reason) {
        afterCommit(Result.REVERSAL_REJECTED, reason.toLowerCase(Locale.ROOT));
    }

    /**
     * Counts a rejected rectification once the transaction that publishes it commits.
     * @param reason reason of the rejection
     */
    void adjustmentRejected(String reason) {
        afterCommit(Result.ADJUSTMENT_REJECTED, reason.toLowerCase(Locale.ROOT));
    }

    private void afterCommit(Result result, String reason) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            count(result, reason);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // The commit already happened: a failure to count must not fail the consumer.
                try {
                    count(result, reason);
                } catch (RuntimeException e) {
                    log.warn("Could not count {} {}", LIQUIDATION, result, e);
                }
            }
        });
    }

    private void count(Result result, String reason) {
        counter(result, reason).increment();
    }

    private Counter counter(Result result, String reason) {
        return Counter.builder(LIQUIDATION)
                .description("Closures of Motor by result and reason")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .tag("reason", reason)
                .register(registry);
    }
}
