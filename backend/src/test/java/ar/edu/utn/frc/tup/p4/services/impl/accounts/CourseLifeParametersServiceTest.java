package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidLifeParameterResponseException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.Par12Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Per-cohort PAR-12 from Courses: a short cache, and no value at all without Courses. */
class CourseLifeParametersServiceTest {
    private static final String COHORT = "7d8c8f6e-6dd8-4b74-9dc5-9d6d1c2f5e10";
    private static final String OTHER_COHORT = "11111111-1111-1111-1111-111111111111";
    private static final Duration TTL = Duration.ofSeconds(60);
    private static final Instant START = Instant.parse("2026-10-20T12:00:00Z");

    private final CourseLifeParametersClient client = mock(CourseLifeParametersClient.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final Par12Metrics metrics = new Par12Metrics(registry);
    private final MutableClock clock = new MutableClock(START);
    private final CourseLifeParametersService service = new CourseLifeParametersService(client, metrics, TTL, clock);

    @Test
    void reusesTheValueOfACohortWithinTheTtl() {
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(4, 3, 5));

        assertThat(service.forCohort(COHORT)).isEqualTo(new LifeParameters(4, 3, 5));
        clock.advance(TTL.minusSeconds(1));
        assertThat(service.forCohort(COHORT)).isEqualTo(new LifeParameters(4, 3, 5));

        verify(client, times(1)).fetch(COHORT);
        assertThat(count("hit")).isEqualTo(1);
        assertThat(count("miss")).isEqualTo(1);
    }

    @Test
    void asksCoursesAgainOnceTheTtlExpires() {
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(4, 3, 5), new LifeParameters(5, 5, 8));

        service.forCohort(COHORT);
        clock.advance(TTL);

        assertThat(service.forCohort(COHORT)).isEqualTo(new LifeParameters(5, 5, 8));
        verify(client, times(2)).fetch(COHORT);
    }

    @Test
    void eachCohortHasItsOwnValue() {
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 3));
        when(client.fetch(OTHER_COHORT)).thenReturn(new LifeParameters(2, 5, 8));

        assertThat(service.forCohort(COHORT).maxLives()).isEqualTo(3);
        assertThat(service.forCohort(OTHER_COHORT).maxLives()).isEqualTo(8);
    }

    @Test
    void theSameCohortInAnotherCaseIsTheSameEntry() {
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 3));

        service.forCohort(COHORT);
        service.forCohort(COHORT.toUpperCase());

        verify(client, times(1)).fetch(COHORT);
    }

    @Test
    void coursesGetsTheCohortIdAsItCame() {
        when(client.fetch(COHORT.toUpperCase())).thenReturn(new LifeParameters(1, 3, 3));

        service.forCohort(COHORT.toUpperCase());

        verify(client).fetch(COHORT.toUpperCase());
    }

    @Test
    void freshAlwaysAsksCoursesAndRefreshesTheCache() {
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 3), new LifeParameters(2, 5, 8));

        service.forCohort(COHORT);
        assertThat(service.freshForCohort(COHORT)).isEqualTo(new LifeParameters(2, 5, 8));
        assertThat(service.forCohort(COHORT)).isEqualTo(new LifeParameters(2, 5, 8));

        verify(client, times(2)).fetch(COHORT);
    }

    @Test
    void whatWasPrefetchedIsReadInsideTheTransactionWithoutAskingCoursesAgain() {
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 5));

        try (LifeParametersProvider.Prefetch ignored = service.prefetch(COHORT)) {
            assertThat(service.prefetched(COHORT)).isEqualTo(new LifeParameters(1, 3, 5));
            assertThat(service.prefetched(COHORT.toUpperCase())).isEqualTo(new LifeParameters(1, 3, 5));
        }

        verify(client, times(1)).fetch(COHORT);
    }

    @Test
    void prefetchWorksWithTheCacheOff() {
        CourseLifeParametersService uncached = new CourseLifeParametersService(client, metrics, Duration.ZERO, clock);
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 5));

        try (LifeParametersProvider.Prefetch ignored = uncached.prefetch(COHORT)) {
            assertThat(uncached.prefetched(COHORT)).isEqualTo(new LifeParameters(1, 3, 5));
        }

        verify(client, times(1)).fetch(COHORT);
    }

    @Test
    void aFailedPrefetchNeverThrowsAndTheTransactionFailsWithoutAskingCourses() {
        when(client.fetch(COHORT)).thenThrow(unavailable());

        try (LifeParametersProvider.Prefetch ignored = service.prefetch(COHORT)) {
            assertThatThrownBy(() -> service.prefetched(COHORT))
                    .isInstanceOf(LifeParametersUnavailableException.class);
        }

        verify(client, times(1)).fetch(COHORT);
    }

    @Test
    void prefetchedGivesTheFailureOfCoursesAsTheCause() {
        when(client.fetch(COHORT)).thenThrow(unavailable());

        try (LifeParametersProvider.Prefetch ignored = service.prefetch(COHORT)) {
            assertThatThrownBy(() -> service.prefetched(COHORT))
                    .isInstanceOf(LifeParametersUnavailableException.class)
                    .hasRootCauseInstanceOf(GatewayCallException.class);
        }
    }

    @Test
    void closingThePrefetchForgetsTheFailureToo() {
        when(client.fetch(COHORT)).thenThrow(unavailable());

        service.prefetch(COHORT).close();

        assertThatThrownBy(() -> service.prefetched(COHORT))
                .isInstanceOf(LifeParametersUnavailableException.class)
                .hasNoCause();
    }

    @Test
    void closingThePrefetchForgetsTheValue() {
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 5));

        service.prefetch(COHORT).close();

        assertThatThrownBy(() -> service.prefetched(COHORT)).isInstanceOf(LifeParametersUnavailableException.class);
    }

    @Test
    void aNestedPrefetchGivesTheOuterOneItsValueBack() {
        CourseLifeParametersService uncached = new CourseLifeParametersService(client, metrics, Duration.ZERO, clock);
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 5), new LifeParameters(2, 3, 8));

        try (LifeParametersProvider.Prefetch ignored = uncached.prefetch(COHORT)) {
            try (LifeParametersProvider.Prefetch ignoredInner = uncached.prefetch(COHORT)) {
                assertThat(uncached.prefetched(COHORT).maxLives()).isEqualTo(8);
            }
            assertThat(uncached.prefetched(COHORT).maxLives()).isEqualTo(5);
        }
    }

    @Test
    void prefetchedIsPerThread() throws Exception {
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 5));
        java.util.concurrent.atomic.AtomicReference<Throwable> otherThread = new java.util.concurrent.atomic.AtomicReference<>();

        try (LifeParametersProvider.Prefetch ignored = service.prefetch(COHORT)) {
            Thread reader = new Thread(() -> {
                try {
                    service.prefetched(COHORT);
                } catch (LifeParametersUnavailableException expected) {
                    otherThread.set(expected);
                }
            });
            reader.start();
            reader.join();
        }

        assertThat(otherThread.get()).isInstanceOf(LifeParametersUnavailableException.class);
    }

    @Test
    void prefetchIgnoresAMissingCohortWithoutAskingCourses() {
        service.prefetch(null).close();
        service.prefetch(" ").close();

        org.mockito.Mockito.verifyNoInteractions(client);
    }

    @Test
    void aFreshReadIsNotCountedAsACacheMiss() {
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 5));

        service.freshForCohort(COHORT);

        assertThat(registry.find(Par12Metrics.CACHE_METRIC).tag("result", "miss").counter()).isNull();
        assertThat(count("refresh")).isEqualTo(1);
    }

    @Test
    void anExpiredValueIsNeverUsedWhenCoursesFails() {
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 3)).thenThrow(unavailable());

        service.forCohort(COHORT);
        clock.advance(TTL);

        assertThatThrownBy(() -> service.forCohort(COHORT))
                .isInstanceOf(LifeParametersUnavailableException.class)
                .hasCauseInstanceOf(GatewayCallException.class);
    }

    @Test
    void anUnusableAnswerOfCoursesIsUnavailable() {
        when(client.fetch(COHORT)).thenThrow(new InvalidLifeParameterResponseException("bad", null,
                new IllegalArgumentException("bad")));

        assertThatThrownBy(() -> service.freshForCohort(COHORT))
                .isInstanceOf(LifeParametersUnavailableException.class)
                .hasCauseInstanceOf(InvalidLifeParameterResponseException.class);
    }

    @Test
    void aFailureIsNotCachedAndTheNextReadAsksAgain() {
        when(client.fetch(COHORT)).thenThrow(unavailable()).thenReturn(new LifeParameters(1, 3, 3));

        assertThatThrownBy(() -> service.forCohort(COHORT)).isInstanceOf(LifeParametersUnavailableException.class);
        assertThat(service.forCohort(COHORT)).isEqualTo(new LifeParameters(1, 3, 3));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "PT-1S"})
    void aZeroOrNegativeTtlTurnsTheCacheOff(String ttl) {
        CourseLifeParametersService uncached =
                new CourseLifeParametersService(client, metrics, Duration.parse(ttl), clock);
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 3));

        uncached.forCohort(COHORT);
        uncached.forCohort(COHORT);

        verify(client, times(2)).fetch(COHORT);
    }

    @Test
    void theSpringConstructorUsesTheSystemClock() {
        CourseLifeParametersService wired = new CourseLifeParametersService(client, metrics, TTL);
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 3));

        wired.forCohort(COHORT);
        wired.forCohort(COHORT);

        verify(client, times(1)).fetch(COHORT);
    }

    @Test
    void aBlankCohortIsRejectedWithoutAskingCourses() {
        assertThatThrownBy(() -> service.forCohort(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.forCohort(null)).isInstanceOf(NullPointerException.class);
    }

    private double count(String result) {
        return registry.get(Par12Metrics.CACHE_METRIC).tag("result", result).counter().count();
    }

    private static GatewayCallException unavailable() {
        return new GatewayCallException(new Details(Reason.UNAVAILABLE, "Courses", "GET PAR-12", 503,
                "check Gateway and Courses availability"), null);
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
