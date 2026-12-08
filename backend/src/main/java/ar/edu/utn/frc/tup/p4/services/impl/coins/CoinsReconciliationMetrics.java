package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinsReconciliationRunSummary;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * Coins reconciliation job metrics, exposed at /actuator/prometheus. Names
 * accounting.coins.reconciliation.* and low-cardinality tags (platform
 * convention, S5): never an account or student id.
 */
@Component
public class CoinsReconciliationMetrics {

    /** Runs of the job by result. */
    public static final String RUNS = "accounting.coins.reconciliation.runs";

    /** Accounts visited that could or could not be verified. */
    public static final String ACCOUNTS = "accounting.coins.reconciliation.accounts";

    /** Accounts whose balance differs from the ledger. */
    public static final String DISCREPANCIES = "accounting.coins.reconciliation.discrepancies";

    /** Duration of each completed run. */
    public static final String DURATION = "accounting.coins.reconciliation.duration";

    /** Epoch seconds when the last run finished, whatever its result. */
    public static final String LAST_RUN = "accounting.coins.reconciliation.last.run";

    /** How a run of the job ended. */
    public enum RunResult {
        /** It visited every account. */
        COMPLETED,
        /** It stopped with an exception. */
        FAILED
    }

    /** How one visited account ended. */
    public enum AccountResult {
        /** Balance matches the ledger. */
        CONSISTENT,
        /** It could not be verified: a read failure. */
        INCONCLUSIVE
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /** Gauge value: epoch seconds of the last finished run, 0 if none. */
    private final AtomicLong lastRunEpochSeconds = new AtomicLong();

    /**
     * Registers the last-run gauge and every counter at 0, like the lives
     * reconciliation: without the series, increase() misses the first run of
     * each pod (the step from "does not exist" to 7 is not an increase).
     * @param meterRegistry Micrometer registry of the application
     */
    public CoinsReconciliationMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        Gauge.builder(LAST_RUN, lastRunEpochSeconds, AtomicLong::get)
                .description("Epoch seconds when the last coins reconciliation run finished; 0 if none")
                .baseUnit("seconds")
                .register(registry);
        for (RunResult result : RunResult.values()) {
            runCounter(result);
        }
        for (AccountResult result : AccountResult.values()) {
            accountsCounter(result);
        }
        discrepancyCounter();
    }

    /**
     * Records a run that visited every account.
     * @param summary outcome of the run
     */
    public void runCompleted(CoinsReconciliationRunSummary summary) {
        countRun(RunResult.COMPLETED);
        countAccounts(AccountResult.CONSISTENT, summary.consistentAccounts());
        countAccounts(AccountResult.INCONCLUSIVE, summary.inconclusiveAccounts());
        discrepancyCounter().increment(summary.discrepancyAccounts());
        Timer.builder(DURATION)
                .description("Duration of a completed coins reconciliation run")
                .register(registry)
                .record(Duration.between(summary.startedAt(), summary.finishedAt()));
        lastRunEpochSeconds.set(Instant.now().getEpochSecond());
    }

    /** Records a run that stopped with an exception. */
    public void runFailed() {
        countRun(RunResult.FAILED);
        lastRunEpochSeconds.set(Instant.now().getEpochSecond());
    }

    private void countRun(RunResult result) {
        runCounter(result).increment();
    }

    private void countAccounts(AccountResult result, int count) {
        accountsCounter(result).increment(count);
    }

    private Counter runCounter(RunResult result) {
        return Counter.builder(RUNS)
                .description("Coins reconciliation runs by result")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }

    private Counter accountsCounter(AccountResult result) {
        return Counter.builder(ACCOUNTS)
                .description("Accounts visited by the coins reconciliation by result")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }

    private Counter discrepancyCounter() {
        return Counter.builder(DISCREPANCIES)
                .description("Accounts whose total balance differs from the ledger")
                .register(registry);
    }
}
