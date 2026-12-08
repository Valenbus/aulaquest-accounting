package ar.edu.utn.frc.tup.p4.services.accounts;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * Metrics of the reserved diagnostic (#511, OBS-02): reserved_balance and
 * reserved_lives against the PENDING holds of each account. Every series
 * exists at 0 from startup, so increase() sees the first discrepancy.
 */
@Component
public class ReservedReconciliationMetrics {

    /** Runs of the job by result. */
    public static final String RUNS = "accounting.accounts.reserved.reconciliation.runs";

    /** Accounts whose reserved counter does not match their holds, by kind of hold and reason. */
    public static final String DISCREPANCIES = "accounting.accounts.reserved.reconciliation.discrepancies";

    /** Runs whose list of accounts was cut at the limit, by kind of hold. */
    public static final String TRUNCATED = "accounting.accounts.reserved.reconciliation.truncated";

    /** Epoch seconds when the last run finished, whatever its result. */
    public static final String LAST_RUN = "accounting.accounts.reserved.reconciliation.last.run";

    /** How a run of the job ended. */
    public enum RunResult {
        /** It read both kinds of hold. */
        COMPLETED,
        /** It stopped with an exception. */
        FAILED
    }

    /** Kind of hold whose reserved counter was checked; the value is the package of its domain. */
    public enum HoldDomain {
        /** coin_holds against reserved_balance. */
        COINHOLDS,
        /** life_holds against reserved_lives. */
        LIFEHOLDS
    }

    /** What does not match. */
    public enum Reason {
        /** The reserved counter differs from the sum of the PENDING holds. */
        PENDING_MISMATCH,
        /** reserved_balance is above total_balance (coins only). */
        RESERVED_ABOVE_TOTAL
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /** Gauge value: epoch seconds of the last finished run, 0 if none. */
    private final AtomicLong lastRunEpochSeconds = new AtomicLong();

    /**
     * Registers the gauge and every valid series at 0.
     * @param meterRegistry Micrometer registry of the application
     */
    public ReservedReconciliationMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        Gauge.builder(LAST_RUN, lastRunEpochSeconds, AtomicLong::get)
                .description("Epoch seconds when the last reserved reconciliation run finished; 0 if none")
                .baseUnit("seconds")
                .register(registry);
        for (RunResult result : RunResult.values()) {
            runCounter(result);
        }
        discrepancyCounter(HoldDomain.COINHOLDS, Reason.PENDING_MISMATCH);
        discrepancyCounter(HoldDomain.COINHOLDS, Reason.RESERVED_ABOVE_TOTAL);
        discrepancyCounter(HoldDomain.LIFEHOLDS, Reason.PENDING_MISMATCH);
        for (HoldDomain domain : HoldDomain.values()) {
            truncatedCounter(domain);
        }
    }

    /**
     * Counts a run that listed fewer accounts than did not match.
     * @param domain kind of hold whose list was cut
     */
    public void listCut(HoldDomain domain) {
        truncatedCounter(domain).increment();
    }

    /**
     * Counts one account that does not match, the same one that leaves its CRITICAL line.
     * @param domain kind of hold
     * @param reason what does not match
     */
    public void discrepancy(HoldDomain domain, Reason reason) {
        if (domain == HoldDomain.LIFEHOLDS && reason == Reason.RESERVED_ABOVE_TOTAL) {
            throw new IllegalArgumentException("Lives have no reserved-above-total check");
        }
        discrepancyCounter(domain, reason).increment();
    }

    /** Records a run that read both kinds of hold. */
    public void runCompleted() {
        runCounter(RunResult.COMPLETED).increment();
        lastRunEpochSeconds.set(Instant.now().getEpochSecond());
    }

    /** Records a run that stopped with an exception. */
    public void runFailed() {
        runCounter(RunResult.FAILED).increment();
        lastRunEpochSeconds.set(Instant.now().getEpochSecond());
    }

    private Counter runCounter(RunResult result) {
        return Counter.builder(RUNS)
                .description("Reserved reconciliation runs by result")
                .tag("result", tag(result))
                .register(registry);
    }

    private Counter truncatedCounter(HoldDomain domain) {
        return Counter.builder(TRUNCATED)
                .description("Reserved reconciliation runs that cut the list of accounts at the limit")
                .tag("domain", tag(domain))
                .register(registry);
    }

    private Counter discrepancyCounter(HoldDomain domain, Reason reason) {
        return Counter.builder(DISCREPANCIES)
                .description("Accounts whose reserved counter does not match their PENDING holds")
                .tag("domain", tag(domain))
                .tag("reason", tag(reason))
                .register(registry);
    }

    private static String tag(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
