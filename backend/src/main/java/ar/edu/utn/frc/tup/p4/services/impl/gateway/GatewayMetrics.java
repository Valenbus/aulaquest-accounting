package ar.edu.utn.frc.tup.p4.services.impl.gateway;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Locale;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Metrics of the calls Accounting makes to other services through the Gateway
 * (#509, OBS-04). target is the audience of the call (course-service,
 * backoffice-service...), a fixed set of the platform registry; never a path,
 * an id or a person.
 */
@Component
public class GatewayMetrics {

    /** Logger of a failure to record, never of the call itself. */
    private static final Logger LOGGER = LoggerFactory.getLogger(GatewayMetrics.class);

    /** Each call to another service, by target and result, with its duration. */
    public static final String REQUESTS = "accounting.gateway.requests";

    /** 1 while the circuit of a target is open; 0 closed or half open. */
    public static final String CIRCUIT_OPEN = "accounting.gateway.circuit.open";

    /** How a call ended. */
    public enum Result {
        /** The target answered with a body Accounting could read. */
        SUCCESS,
        /** Timeout, refused connection or a transient status: counts toward the circuit. */
        UNAVAILABLE,
        /** Denied by the Gateway or the target (403, or a 401 that is not about the token). */
        FORBIDDEN,
        /** The resource does not exist, or the route is not allowlisted. */
        NOT_FOUND,
        /** The Gateway rejected the service token. */
        UNAUTHORIZED,
        /** Another status, or a body Accounting cannot read. */
        BAD_RESPONSE,
        /** Any other failure of the call. */
        FAILED,
        /** Refused without calling: the circuit of the target is open. */
        CIRCUIT_OPEN,
        /** Refused without calling: too many calls in flight to the target. */
        BULKHEAD_FULL
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /**
     * Creates the metrics; each target registers its series when its guard is built.
     * @param meterRegistry Micrometer registry of the application
     */
    public GatewayMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
    }

    /**
     * Registers every series of a target at 0 and the gauge of its circuit.
     * @param target audience of the target service
     * @param circuitOpen tells whether its circuit refuses calls right now
     */
    public void registerTarget(String target, Supplier<Boolean> circuitOpen) {
        for (Result result : Result.values()) {
            timer(target, result);
        }
        Gauge.builder(CIRCUIT_OPEN, () -> Boolean.TRUE.equals(circuitOpen.get()) ? 1 : 0)
                .description("1 while the circuit of a target service refuses calls, 0 otherwise")
                .tag("target", target)
                .register(registry);
    }

    /**
     * Records one call, also a refused one (with the time it took to refuse it).
     * @param target audience of the target service
     * @param result how the call ended
     * @param duration how long it took
     */
    public void record(String target, Result result, Duration duration) {
        // A metric never changes the result: it runs in the finally of the call.
        try {
            timer(target, result).record(duration);
        } catch (RuntimeException failure) {
            LOGGER.warn("Could not record {} for {}", REQUESTS, target, failure);
        }
    }

    private Timer timer(String target, Result result) {
        return Timer.builder(REQUESTS)
                .description("Calls to other services through the Gateway by target and result")
                .tag("target", target)
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }
}
