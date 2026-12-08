package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * What the job of stale reservations did with each attempt (and with each
 * organization that failed), at /actuator/prometheus. Name
 * accounting.challenges.stale.reservations and only the result tag: never
 * an account, attempt or organization id (metrics.md).
 */
@Slf4j
@Component
public class StaleReservationMetrics {

    /** Attempts by what the job did. */
    public static final String STALE_RESERVATIONS = "accounting.challenges.stale.reservations";

    /** Runs of the job by result (JOB-01): a run cut by an error of ours is seen. */
    public static final String RUNS = "accounting.challenges.stale.reservations.runs";

    /** How a run of the job ended. */
    public enum RunResult {
        /** It went through every candidate, whatever happened to each one. */
        COMPLETED,
        /** An error of Accounting stopped it. */
        FAILED
    }

    /** What the job did with one attempt. */
    public enum Result {
        /** The engine confirmed the end and the reservation was released. */
        RELEASED,
        /** Not enough proof: asked again later. */
        KEPT,
        /** The engine confirmed the end, but nothing was left to release (JOB-01). */
        NOTHING_TO_RELEASE,
        /** The release failed and stays for the next run. */
        FAILED,
        /** Our own error: once per organization, or once for the group without one. */
        ORGANIZATION_FAILED,
        /** The engine did not answer for an organization: counted once per organization. */
        ENGINE_UNANSWERED
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /**
     * Registers every series at 0, so increase() sees the first one.
     * @param meterRegistry Micrometer registry of the application
     */
    public StaleReservationMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        for (Result result : Result.values()) {
            counter(result);
        }
        for (RunResult result : RunResult.values()) {
            runCounter(result);
        }
    }

    /**
     * Counts one attempt.
     * @param result what the job did with it
     */
    public void count(Result result) {
        try {
            counter(result).increment();
        } catch (RuntimeException e) {
            log.warn("Could not count {} {}", STALE_RESERVATIONS, result, e);
        }
    }

    /**
     * Counts one run.
     * @param result how it ended
     */
    public void run(RunResult result) {
        try {
            runCounter(result).increment();
        } catch (RuntimeException e) {
            log.warn("Could not count {} {}", RUNS, result, e);
        }
    }

    private Counter runCounter(RunResult result) {
        return Counter.builder(RUNS)
                .description("Runs of the stale reservation job by result")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }

    private Counter counter(Result result) {
        return Counter.builder(STALE_RESERVATIONS)
                .description("Reservations of challenge attempts checked against the engine, by result")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }
}
