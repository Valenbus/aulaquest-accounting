package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.accounts.Par12Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A new account takes a PAR-12 read for its cohort within the fresh window, with one GET in
 * flight per cohort (decision 2026-11-19, #510, SCALE-01): a mass enrollment no longer asks
 * Courses once per student.
 */
class CourseLifeParametersFreshWindowTest {

    private static final String COHORT = "7d8c8f6e-6dd8-4b74-9dc5-9d6d1c2f5e10";
    private static final String OTHER_COHORT = "11111111-1111-1111-1111-111111111111";
    private static final Duration WINDOW = Duration.ofSeconds(10);
    private static final LifeParameters PAR12 = new LifeParameters(4, 3, 5);

    private final CourseLifeParametersClient client = mock(CourseLifeParametersClient.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final Par12Metrics metrics = new Par12Metrics(registry);
    private final MovableClock clock = new MovableClock(Instant.parse("2026-11-19T12:00:00Z"));
    private final CourseLifeParametersService service =
            new CourseLifeParametersService(client, metrics, Duration.ofSeconds(60), WINDOW, clock);

    @Test
    @DisplayName("within the window the next new account of the cohort does not ask Courses")
    void reusesAValueReadWithinTheWindow() {
        when(client.fetch(COHORT)).thenReturn(PAR12);

        assertThat(service.freshForCohort(COHORT)).isEqualTo(PAR12);
        clock.advance(WINDOW.minusMillis(1));
        assertThat(service.freshForCohort(COHORT)).isEqualTo(PAR12);

        verify(client, times(1)).fetch(COHORT);
        assertThat(cache("fresh_reuse")).isEqualTo(1);
        assertThat(fetches("fresh")).isEqualTo(1);
    }

    @Test
    @DisplayName("once the window passes the new account asks Courses again")
    void asksAgainAfterTheWindow() {
        when(client.fetch(COHORT)).thenReturn(PAR12, new LifeParameters(5, 2, 4));

        service.freshForCohort(COHORT);
        clock.advance(WINDOW);

        assertThat(service.freshForCohort(COHORT)).isEqualTo(new LifeParameters(5, 2, 4));
        verify(client, times(2)).fetch(COHORT);
    }

    @Test
    @DisplayName("a value another flow read within the window also serves, but never an older cached one")
    void anyReadWithinTheWindowServesButNotTheCache() {
        when(client.fetch(COHORT)).thenReturn(PAR12, new LifeParameters(5, 2, 4));

        service.forCohort(COHORT);
        assertThat(service.freshForCohort(COHORT)).isEqualTo(PAR12);
        clock.advance(WINDOW.plusSeconds(1));

        // forCohort would still answer from its 60 s cache; the new account asks again.
        assertThat(service.freshForCohort(COHORT)).isEqualTo(new LifeParameters(5, 2, 4));
        verify(client, times(2)).fetch(COHORT);
    }

    @Test
    @DisplayName("two new accounts of the same cohort at the same time make a single GET")
    void oneCallInFlightPerCohort() throws Exception {
        CountDownLatch asked = new CountDownLatch(1);
        CountDownLatch answer = new CountDownLatch(1);
        when(client.fetch(COHORT)).thenAnswer(invocation -> {
            asked.countDown();
            assertThat(answer.await(5, TimeUnit.SECONDS)).isTrue();
            return PAR12;
        });

        CompletableFuture<LifeParameters> first = CompletableFuture.supplyAsync(() -> service.freshForCohort(COHORT));
        assertThat(asked.await(5, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<LifeParameters> second = new CompletableFuture<>();
        Thread waiter = start(() -> second.complete(service.freshForCohort(COHORT)));
        awaitWaiting(waiter);
        answer.countDown();

        assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(PAR12);
        assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(PAR12);
        verify(client, times(1)).fetch(COHORT);
    }

    @Test
    @DisplayName("if the GET in flight ends with an Error, the waiters fail instead of hanging")
    void aWaiterNeverHangs() throws Exception {
        CountDownLatch asked = new CountDownLatch(1);
        CountDownLatch answer = new CountDownLatch(1);
        when(client.fetch(COHORT)).thenAnswer(invocation -> {
            asked.countDown();
            assertThat(answer.await(5, TimeUnit.SECONDS)).isTrue();
            throw new StackOverflowError("broken");
        });

        CompletableFuture<Throwable> leader = CompletableFuture.supplyAsync(() -> failureOf(service, COHORT));
        assertThat(asked.await(5, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Throwable> waiter = new CompletableFuture<>();
        awaitWaiting(start(() -> waiter.complete(failureOf(service, COHORT))));
        answer.countDown();

        assertThat(leader.get(5, TimeUnit.SECONDS)).isInstanceOf(StackOverflowError.class);
        assertThat(waiter.get(5, TimeUnit.SECONDS)).isInstanceOf(LifeParametersUnavailableException.class);
        assertThat(cache("fresh_reuse")).isZero();
    }

    // Review of #595: the waiter never waits longer than the call itself could last, so a thread
    // of the GET that hangs does not hold the listener up to max.poll.interval.ms.
    @Test
    @DisplayName("a waiter gives up after fresh-wait if the GET in flight hangs, and its event is retried")
    void aWaiterGivesUpAfterTheWait() throws Exception {
        CourseLifeParametersService bounded = new CourseLifeParametersService(client, metrics,
                Duration.ofSeconds(60), WINDOW, Duration.ofMillis(100), clock);
        CountDownLatch asked = new CountDownLatch(1);
        CountDownLatch answer = new CountDownLatch(1);
        when(client.fetch(COHORT)).thenAnswer(invocation -> {
            asked.countDown();
            assertThat(answer.await(5, TimeUnit.SECONDS)).isTrue();
            return PAR12;
        });

        CompletableFuture<LifeParameters> leader = CompletableFuture.supplyAsync(() -> bounded.freshForCohort(COHORT));
        assertThat(asked.await(5, TimeUnit.SECONDS)).isTrue();
        Throwable waited = failureOf(bounded, COHORT);
        answer.countDown();

        assertThat(waited).isInstanceOf(LifeParametersUnavailableException.class).hasNoCause();
        assertThat(leader.get(5, TimeUnit.SECONDS)).isEqualTo(PAR12);
        assertThat(cache("fresh_reuse")).isZero();
        verify(client, times(1)).fetch(COHORT);
    }

    @Test
    @DisplayName("the wait for the GET in flight must be positive")
    void theWaitMustBePositive() {
        assertThatThrownBy(() -> new CourseLifeParametersService(client, metrics, Duration.ofSeconds(60), WINDOW,
                Duration.ZERO, clock)).isInstanceOf(IllegalArgumentException.class);
    }

    private static Thread start(Runnable work) {
        Thread thread = new Thread(work, "par12-waiter");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    // The waiter is parked on the future of the GET in flight: nothing else in its path blocks.
    private static void awaitWaiting(Thread waiter) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (waiter.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
            TimeUnit.MILLISECONDS.sleep(5);
        }
        assertThat(waiter.getState()).as("the waiter is waiting for the GET in flight")
                .isEqualTo(Thread.State.TIMED_WAITING);
    }

    private static Throwable failureOf(CourseLifeParametersService target, String cohort) {
        try {
            target.freshForCohort(cohort);
            return null;
        } catch (Throwable failure) {
            return failure;
        }
    }

    @Test
    @DisplayName("a failure is not remembered: the next new account asks Courses again")
    void aFailureIsNotReused() {
        when(client.fetch(COHORT))
                .thenThrow(new GatewayCallException(new Details(Reason.UNAVAILABLE, "Courses", "GET", 503, "down"),
                        null))
                .thenReturn(PAR12);

        assertThatThrownBy(() -> service.freshForCohort(COHORT)).isInstanceOf(LifeParametersUnavailableException.class);
        assertThat(service.freshForCohort(COHORT)).isEqualTo(PAR12);
        verify(client, times(2)).fetch(COHORT);
    }

    @Test
    @DisplayName("each cohort has its own value")
    void cohortsDoNotShare() {
        when(client.fetch(COHORT)).thenReturn(PAR12);
        when(client.fetch(OTHER_COHORT)).thenReturn(new LifeParameters(1, 1, 1));

        service.freshForCohort(COHORT);

        assertThat(service.freshForCohort(OTHER_COHORT)).isEqualTo(new LifeParameters(1, 1, 1));
        verify(client, times(1)).fetch(OTHER_COHORT);
    }

    @Test
    @DisplayName("a zero window asks Courses for every new account, as before")
    void aZeroWindowAlwaysAsks() {
        CourseLifeParametersService always =
                new CourseLifeParametersService(client, metrics, Duration.ofSeconds(60), Duration.ZERO, clock);
        when(client.fetch(COHORT)).thenReturn(PAR12);

        always.freshForCohort(COHORT);
        always.freshForCohort(COHORT);

        verify(client, times(2)).fetch(COHORT);
    }

    private double cache(String result) {
        var counter = registry.find(Par12Metrics.CACHE_METRIC).tag("result", result).counter();
        return counter == null ? 0 : counter.count();
    }

    private double fetches(String action) {
        return registry.get(Par12Metrics.FETCH_METRIC).tag("action", action).tag("result", "fetched").counter()
                .count();
    }

    /** Clock the test moves by hand. */
    private static final class MovableClock extends Clock {
        private Instant now;

        MovableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
