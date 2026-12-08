package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.exceptions.AnalyticReadBusyException;
import ar.edu.utn.frc.tup.p4.shared.AnalyticRead;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SCALE-04 (#528): only a fixed number of analytic reads run at a time, and every place comes back. */
class AnalyticReadLimiterTest {

    private static final int PLACES = 2;
    private static final long RELEASE_DELAY_MILLIS = 200;

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AnalyticReadMetrics metrics = new AnalyticReadMetrics(registry);
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private AnalyticReadLimiter limiter;
    private HandlerMethod analytic;
    private HandlerMethod other;

    @BeforeEach
    void setUp() throws NoSuchMethodException {
        metrics.initializeMeters();
        limiter = new AnalyticReadLimiter(PLACES, Duration.ZERO, metrics);
        analytic = new HandlerMethod(new Endpoints(), Endpoints.class.getMethod("panel"));
        other = new HandlerMethod(new Endpoints(), Endpoints.class.getMethod("reservation"));
    }

    @Test
    void aRouteWithoutTheAnnotationNeverTakesAPlace() throws InterruptedException {
        for (int i = 0; i < PLACES + 1; i++) {
            assertTrue(limiter.preHandle(new MockHttpServletRequest(), response, other));
        }

        assertEquals(PLACES, limiter.availablePermits());
    }

    @Test
    void aReadTakesAPlaceAndGivesItBackWhenItEnds() throws InterruptedException {
        MockHttpServletRequest request = new MockHttpServletRequest();

        assertTrue(limiter.preHandle(request, response, analytic));
        assertEquals(PLACES - 1, limiter.availablePermits());

        limiter.afterCompletion(request, response, analytic, new IllegalStateException("the read failed"));
        assertEquals(PLACES, limiter.availablePermits());
    }

    @Test
    void oneReadTooManyIsRejectedAndCounted() throws InterruptedException {
        for (int i = 0; i < PLACES; i++) {
            limiter.preHandle(new MockHttpServletRequest(), response, analytic);
        }
        MockHttpServletRequest rejected = new MockHttpServletRequest();

        assertThrows(AnalyticReadBusyException.class, () -> limiter.preHandle(rejected, response, analytic));
        assertEquals(1, registry.get(AnalyticReadMetrics.REJECTED).tag("reason", "busy").counter().count());

        // The rejected one never held a place: its afterCompletion gives nothing back.
        limiter.afterCompletion(rejected, response, analytic, null);
        assertEquals(0, limiter.availablePermits());
    }

    @Test
    void aPlaceIsGivenBackOnlyOnce() throws InterruptedException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        limiter.preHandle(request, response, analytic);

        limiter.afterCompletion(request, response, analytic, null);
        limiter.afterCompletion(request, response, analytic, null);

        assertEquals(PLACES, limiter.availablePermits());
    }

    @Test
    void aReadWaitsForAPlaceThatFreesUpInTime() throws InterruptedException {
        AnalyticReadLimiter waiting = new AnalyticReadLimiter(1, Duration.ofSeconds(5), metrics);
        MockHttpServletRequest first = new MockHttpServletRequest();
        waiting.preHandle(first, response, analytic);
        Thread release = new Thread(() -> {
            try {
                // Late enough that the second read is already waiting.
                Thread.sleep(RELEASE_DELAY_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            waiting.afterCompletion(first, response, analytic, null);
        });

        long start = System.nanoTime();
        release.start();
        boolean admitted = waiting.preHandle(new MockHttpServletRequest(), response, analytic);
        long waitedMillis = Duration.ofNanos(System.nanoTime() - start).toMillis();
        release.join();

        assertTrue(admitted);
        assertTrue(waitedMillis >= RELEASE_DELAY_MILLIS / 2, "it got in after " + waitedMillis + " ms");
        assertEquals(0, registry.get(AnalyticReadMetrics.REJECTED).tag("reason", "busy").counter().count());
    }

    @Test
    void anInterruptedWaitIsA503ThatKeepsTheInterruptAndIsNotCountedAsBusy() {
        AnalyticReadLimiter waiting = new AnalyticReadLimiter(1, Duration.ofSeconds(5), metrics);
        waiting.preHandle(new MockHttpServletRequest(), response, analytic);
        MockHttpServletRequest interrupted = new MockHttpServletRequest();

        Thread.currentThread().interrupt();
        try {
            assertThrows(AnalyticReadBusyException.class, () -> waiting.preHandle(interrupted, response, analytic));
            assertTrue(Thread.currentThread().isInterrupted(), "the interrupt must survive");
        } finally {
            // Clears the flag so the next test does not inherit it.
            Thread.interrupted();
        }
        assertFalse(AnalyticReadLimiter.holdsPlace(interrupted));
        assertEquals(0, registry.get(AnalyticReadMetrics.REJECTED).tag("reason", "busy").counter().count());
    }

    @Test
    void aLimitWithoutPlacesOrWithANegativeWaitDoesNotStart() {
        assertThrows(IllegalArgumentException.class, () -> new AnalyticReadLimiter(0, Duration.ZERO, metrics));
        assertThrows(IllegalArgumentException.class,
                () -> new AnalyticReadLimiter(1, Duration.ofMillis(-1), metrics));
    }

    /** Two handlers: one analytic read and one route that is not. */
    static final class Endpoints {
        /** An analytic read. */
        @AnalyticRead
        public void panel() {
            // only its annotation matters
        }

        /** A route that is not an analytic read. */
        public void reservation() {
            // only its missing annotation matters
        }
    }
}
