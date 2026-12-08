package ar.edu.utn.frc.tup.p4.services.impl.gateway;

import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClientProperties;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.GatewayMetrics.Result;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Protects the request threads from a slow or broken service (#509). Per
 * audience there is a limit of calls in flight and a circuit breaker. It
 * opens on UNAVAILABLE failures or on slow calls, never on a 403 or 404.
 * A refused call fails at once as UNAVAILABLE, with a Retry-After, and never
 * reaches the Gateway. Every call is recorded in accounting.gateway.requests.
 */
public final class ResilientGatewayCallGuard implements GatewayCallGuard {

    /** Seconds a caller waits after a refusal for a full bulkhead: slots free up fast. */
    private static final String BULKHEAD_RETRY_AFTER_SECONDS = "1";

    /** Limit of calls in flight, the same for every target. */
    private final BulkheadConfig bulkheadConfig;

    /** Thresholds of the circuit, the same for every target. */
    private final CircuitBreakerConfig circuitConfig;

    /** Where each call is recorded. */
    private final GatewayMetrics metrics;

    /**
     * Retry-After of a call refused by an open circuit: the whole time it
     * stays open. An approximation: near the end of that time, or half open
     * with its trial calls in use, the real wait is another.
     */
    private final String openRetryAfterSeconds;

    /** Protections by audience, created the first time a target is called. */
    private final Map<String, Protection> byTarget = new ConcurrentHashMap<>();

    /**
     * Protections of one target service.
     * @param bulkhead limit of calls in flight
     * @param circuit circuit breaker
     */
    private record Protection(Bulkhead bulkhead, CircuitBreaker circuit) {
    }

    /**
     * Builds the guard and the protections of every known target, so their
     * series and the gauge of their circuit exist from startup.
     * @param properties limits and thresholds (app.gateway.*)
     * @param gatewayMetrics where each call is recorded
     */
    public ResilientGatewayCallGuard(GatewayClientProperties properties, GatewayMetrics gatewayMetrics) {
        this.metrics = gatewayMetrics;
        this.bulkheadConfig = BulkheadConfig.custom()
                .maxConcurrentCalls(properties.getMaxConcurrentCalls())
                .maxWaitDuration(properties.getConcurrentCallWait())
                .build();
        this.circuitConfig = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(properties.getCircuitWindow())
                .minimumNumberOfCalls(properties.getCircuitMinimumCalls())
                .failureRateThreshold(properties.getCircuitFailureRate())
                .slowCallDurationThreshold(properties.getCircuitSlowCall())
                .slowCallRateThreshold(properties.getCircuitSlowCallRate())
                .waitDurationInOpenState(properties.getCircuitOpenDuration())
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .permittedNumberOfCallsInHalfOpenState(properties.getCircuitHalfOpenCalls())
                .recordException(ResilientGatewayCallGuard::isOutage)
                .build();
        this.openRetryAfterSeconds = String.valueOf(Math.max(1L, properties.getCircuitOpenDuration().toSeconds()));
        for (ServiceTarget target : ServiceTarget.knownTargets()) {
            protection(target);
        }
    }

    /** {@inheritDoc} */
    @Override
    public <T> T call(ServiceTarget target, String call, Supplier<T> exchange) {
        Protection protection = protection(target);
        long started = System.nanoTime();
        Result result = Result.FAILED;
        try {
            T answer = Bulkhead.decorateSupplier(protection.bulkhead(),
                    () -> throughCircuit(protection.circuit(), exchange)).get();
            result = Result.SUCCESS;
            return answer;
        } catch (CallNotPermittedException refused) {
            result = Result.CIRCUIT_OPEN;
            throw refused(target, call, openRetryAfterSeconds, target.displayName()
                    + " failed too often or answered too slowly: Accounting stopped calling it for a while so the "
                    + "requests do not pile up. It is transient: try again later", refused);
        } catch (BulkheadFullException refused) {
            result = Result.BULKHEAD_FULL;
            throw refused(target, call, BULKHEAD_RETRY_AFTER_SECONDS, "too many calls to " + target.displayName()
                    + " are in flight at the same time; this one was not sent. It is transient: try again later",
                    refused);
        } catch (GatewayCallException failure) {
            result = resultOf(failure.getReason());
            throw failure;
        } finally {
            metrics.record(target.audience(), result, Duration.ofNanos(System.nanoTime() - started));
        }
    }

    // Resilience4j's decorateSupplier only catches Exception: an Error in a
    // half-open trial call would keep its permission, and with 3 of them the
    // circuit could stay half open for good, refusing every call (review of
    // #592). The permission goes back and the Error goes on as it was.
    private static <T> T throughCircuit(CircuitBreaker circuit, Supplier<T> exchange) {
        try {
            return CircuitBreaker.decorateSupplier(circuit, exchange).get();
        } catch (Error fatal) {
            circuit.releasePermission();
            throw fatal;
        }
    }

    private Protection protection(ServiceTarget target) {
        return byTarget.computeIfAbsent(target.audience(), audience -> {
            CircuitBreaker circuit = CircuitBreaker.of(audience, circuitConfig);
            metrics.registerTarget(audience, () -> isOpen(circuit.getState()));
            return new Protection(Bulkhead.of(audience, bulkheadConfig), circuit);
        });
    }

    // Half-open is not open: it lets trial calls through, and with a target
    // called rarely it can last long after the service recovered (review of
    // #592). The alert reads the gauge over a window, so the short half-open
    // moments of a long outage do not reset it.
    private static boolean isOpen(CircuitBreaker.State state) {
        return state == CircuitBreaker.State.OPEN || state == CircuitBreaker.State.FORCED_OPEN;
    }

    private static boolean isOutage(Throwable failure) {
        return failure instanceof GatewayCallException call && call.getReason() == Reason.UNAVAILABLE;
    }

    private static GatewayCallException refused(ServiceTarget target, String call, String retryAfter, String hint,
                                                 Throwable cause) {
        return new GatewayCallException(new Details(Reason.UNAVAILABLE, target.displayName(), call, null, hint),
                retryAfter, cause);
    }

    private static Result resultOf(Reason reason) {
        return switch (reason) {
            case UNAVAILABLE -> Result.UNAVAILABLE;
            case FORBIDDEN, CALLER_UNAUTHENTICATED -> Result.FORBIDDEN;
            case NOT_FOUND -> Result.NOT_FOUND;
            case UNAUTHORIZED -> Result.UNAUTHORIZED;
            case BAD_RESPONSE -> Result.BAD_RESPONSE;
            default -> Result.FAILED;
        };
    }
}
