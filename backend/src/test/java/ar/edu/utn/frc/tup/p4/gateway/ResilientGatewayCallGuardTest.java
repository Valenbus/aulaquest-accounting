package ar.edu.utn.frc.tup.p4.gateway;

import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClientProperties;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.GatewayMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.ResilientGatewayCallGuard;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A slow or broken service cannot take every request thread (#509, API-01): a limit of
 * calls in flight and a circuit breaker per target service, and every call measured.
 */
class ResilientGatewayCallGuardTest {

    private static final String CALL = "GET /api/course/course-cohorts/{id}/membership";

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final GatewayMetrics metrics = new GatewayMetrics(registry);

    @Test
    @DisplayName("every known target has its series and its circuit gauge at 0 from startup")
    void registersEveryKnownTarget() {
        new ResilientGatewayCallGuard(properties(), metrics);

        for (String target : new String[] {"course-service", "backoffice-service", "engine-challenge-service"}) {
            assertEquals(0, registry.get(GatewayMetrics.REQUESTS).tag("target", target).tag("result", "success")
                    .timer().count());
            assertEquals(0, registry.get(GatewayMetrics.CIRCUIT_OPEN).tag("target", target).gauge().value());
        }
        assertEquals(GatewayMetrics.Result.values().length,
                registry.get(GatewayMetrics.REQUESTS).tag("target", "course-service").timers().size());
    }

    @Test
    @DisplayName("an answer is recorded as success under the audience of the target")
    void recordsASuccess() {
        ResilientGatewayCallGuard guard = new ResilientGatewayCallGuard(properties(), metrics);

        assertEquals("ok", guard.call(ServiceTarget.COURSE_PARAMETERS, CALL, () -> "ok"));

        assertEquals(1, timer("course-service", "success"));
    }

    @Test
    @DisplayName("repeated outages open the circuit: the next call fails at once, without calling, with Retry-After")
    void outagesOpenTheCircuit() {
        ResilientGatewayCallGuard guard = new ResilientGatewayCallGuard(properties(), metrics);
        for (int i = 0; i < 4; i++) {
            assertThrows(GatewayCallException.class, () -> guard.call(ServiceTarget.COURSES, CALL,
                    () -> { throw failure(Reason.UNAVAILABLE); }));
        }
        AtomicInteger calls = new AtomicInteger();

        GatewayCallException refused = assertThrows(GatewayCallException.class,
                () -> guard.call(ServiceTarget.COURSES, CALL, () -> calls.incrementAndGet()));

        assertEquals(0, calls.get(), "an open circuit never calls the service");
        assertEquals(Reason.UNAVAILABLE, refused.getReason());
        assertEquals("30", refused.getRetryAfter(), "the time the circuit stays open");
        assertEquals("Courses", refused.getTarget());
        assertTrue(refused.getMessage().contains("stopped calling it"), refused.getMessage());
        assertEquals(4, timer("course-service", "unavailable"));
        assertEquals(1, timer("course-service", "circuit_open"));
        assertEquals(1, registry.get(GatewayMetrics.CIRCUIT_OPEN).tag("target", "course-service").gauge().value());
        assertEquals(0, registry.get(GatewayMetrics.CIRCUIT_OPEN).tag("target", "backoffice-service").gauge()
                .value(), "each target has its own circuit");
    }

    // Review of #592: half-open is not counted as open, and it decides after a
    // few trial calls, so a target called rarely does not stay in it for long.
    @Test
    @DisplayName("a half-open circuit counts as not open and opens again after its 3 trial calls fail")
    void aHalfOpenCircuitIsNotOpenAndDecidesAfterThreeTrialCalls() throws InterruptedException {
        GatewayClientProperties properties = properties();
        properties.setCircuitOpenDuration(Duration.ofMillis(200));
        ResilientGatewayCallGuard guard = new ResilientGatewayCallGuard(properties, metrics);
        for (int i = 0; i < 4; i++) {
            assertThrows(GatewayCallException.class, () -> guard.call(ServiceTarget.COURSES, CALL,
                    () -> { throw failure(Reason.UNAVAILABLE); }));
        }
        assertEquals(1, circuitOpen("course-service"));

        // The circuit turns half-open by itself once its open time is over.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (circuitOpen("course-service") == 1 && System.nanoTime() < deadline) {
            TimeUnit.MILLISECONDS.sleep(20);
        }
        assertEquals(0, circuitOpen("course-service"), "half-open lets trial calls through: it is not open");

        AtomicInteger trials = new AtomicInteger();
        for (int i = 0; i < 3; i++) {
            assertThrows(GatewayCallException.class, () -> guard.call(ServiceTarget.COURSES, CALL,
                    () -> {
                        trials.incrementAndGet();
                        throw failure(Reason.UNAVAILABLE);
                    }));
        }

        assertEquals(3, trials.get(), "the three trial calls reached the service");
        assertEquals(1, circuitOpen("course-service"), "three failed trials are enough to open it again");
    }

    // Review of #592: Resilience4j's decorateSupplier only catches Exception, so
    // an Error in a trial call kept its permission and the circuit could stay
    // half open for good, refusing everything.
    @Test
    @DisplayName("an Error in a half-open trial call gives its permission back: the circuit keeps trying")
    void anErrorInATrialCallGivesItsPermissionBack() throws InterruptedException {
        GatewayClientProperties properties = properties();
        properties.setCircuitOpenDuration(Duration.ofMillis(200));
        ResilientGatewayCallGuard guard = new ResilientGatewayCallGuard(properties, metrics);
        for (int i = 0; i < 4; i++) {
            assertThrows(GatewayCallException.class, () -> guard.call(ServiceTarget.COURSES, CALL,
                    () -> { throw failure(Reason.UNAVAILABLE); }));
        }
        awaitHalfOpen("course-service");

        for (int i = 0; i < 3; i++) {
            InternalError fatal = new InternalError("test");
            Error thrown = assertThrows(InternalError.class, () -> guard.call(ServiceTarget.COURSES, CALL,
                    () -> { throw fatal; }));
            assertSame(fatal, thrown, "the Error reaches the caller as it was");
        }

        assertEquals("trial", guard.call(ServiceTarget.COURSES, CALL, () -> "trial"),
                "the three trial calls that ended in an Error did not use up the permissions");
        assertEquals(3, timer("course-service", "failed"));
    }

    @Test
    @DisplayName("slow calls open the circuit, whatever they answered: a slow denial counts as slow, not as a failure")
    void slowCallsOpenTheCircuit() {
        GatewayClientProperties properties = properties();
        properties.setCircuitSlowCall(Duration.ofMillis(50));
        properties.setCircuitSlowCallRate(50);
        ResilientGatewayCallGuard guard = new ResilientGatewayCallGuard(properties, metrics);
        for (int i = 0; i < 2; i++) {
            assertEquals("late", guard.call(ServiceTarget.COURSES, CALL, () -> {
                sleep(Duration.ofMillis(80));
                return "late";
            }));
            assertThrows(GatewayCallException.class, () -> guard.call(ServiceTarget.COURSES, CALL, () -> {
                sleep(Duration.ofMillis(80));
                throw failure(Reason.FORBIDDEN);
            }));
        }
        AtomicInteger calls = new AtomicInteger();

        GatewayCallException refused = assertThrows(GatewayCallException.class,
                () -> guard.call(ServiceTarget.COURSES, CALL, () -> calls.incrementAndGet()));

        assertEquals(0, calls.get(), "an open circuit never calls the service");
        assertEquals(Reason.UNAVAILABLE, refused.getReason());
        assertEquals(1, circuitOpen("course-service"));
        assertEquals(2, timer("course-service", "forbidden"), "a slow denial is still recorded as a denial");
    }

    @Test
    @DisplayName("a denial, a missing resource or an unreadable body is an answer, not an outage")
    void answersDoNotOpenTheCircuit() {
        ResilientGatewayCallGuard guard = new ResilientGatewayCallGuard(properties(), metrics);
        for (Reason reason : new Reason[] {Reason.FORBIDDEN, Reason.NOT_FOUND, Reason.BAD_RESPONSE,
            Reason.FORBIDDEN, Reason.NOT_FOUND}) {
            GatewayCallException failure = failure(reason);
            GatewayCallException thrown = assertThrows(GatewayCallException.class,
                    () -> guard.call(ServiceTarget.COURSES, CALL, () -> { throw failure; }));
            assertSame(failure, thrown, "the failure of the call reaches the caller as it was");
        }

        assertEquals("still called", guard.call(ServiceTarget.COURSES, CALL, () -> "still called"));
        assertEquals(2, timer("course-service", "forbidden"));
        assertEquals(2, timer("course-service", "not_found"));
        assertEquals(1, timer("course-service", "bad_response"));
    }

    @Test
    @DisplayName("with every slot in use the next call to that target is refused at once, with Retry-After 1")
    void aFullBulkheadRefusesTheCall() throws Exception {
        GatewayClientProperties properties = properties();
        properties.setMaxConcurrentCalls(1);
        properties.setConcurrentCallWait(Duration.ZERO);
        ResilientGatewayCallGuard guard = new ResilientGatewayCallGuard(properties, metrics);
        CountDownLatch inFlight = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<String> slow = CompletableFuture.supplyAsync(() -> guard.call(ServiceTarget.COURSES, CALL,
                () -> {
                    inFlight.countDown();
                    await(release);
                    return "slow";
                }));
        assertTrue(inFlight.await(5, TimeUnit.SECONDS));

        GatewayCallException refused = assertThrows(GatewayCallException.class,
                () -> guard.call(ServiceTarget.COURSES, CALL, () -> "never"));
        String other = guard.call(ServiceTarget.BACKOFFICE_PARAMETERS, CALL, () -> "other target");
        release.countDown();

        assertEquals(Reason.UNAVAILABLE, refused.getReason());
        assertEquals("1", refused.getRetryAfter());
        assertEquals("other target", other, "the limit is per target service");
        assertEquals("slow", slow.get(5, TimeUnit.SECONDS));
        assertEquals(1, timer("course-service", "bulkhead_full"));
    }

    // The circuit turns half-open by itself once its open time is over.
    private void awaitHalfOpen(String target) throws InterruptedException {
        assertEquals(1, circuitOpen(target));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (circuitOpen(target) == 1 && System.nanoTime() < deadline) {
            TimeUnit.MILLISECONDS.sleep(20);
        }
        assertEquals(0, circuitOpen(target), "half-open lets trial calls through: it is not open");
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private double circuitOpen(String target) {
        return registry.get(GatewayMetrics.CIRCUIT_OPEN).tag("target", target).gauge().value();
    }

    private double timer(String target, String result) {
        return registry.get(GatewayMetrics.REQUESTS).tag("target", target).tag("result", result).timer().count();
    }

    private static GatewayClientProperties properties() {
        GatewayClientProperties properties = new GatewayClientProperties();
        properties.setCircuitWindow(4);
        properties.setCircuitMinimumCalls(4);
        properties.setCircuitFailureRate(50);
        properties.setCircuitOpenDuration(Duration.ofSeconds(30));
        return properties;
    }

    private static GatewayCallException failure(Reason reason) {
        return new GatewayCallException(new Details(reason, "Courses", CALL, 503, "test"), null);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
