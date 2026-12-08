package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidLifeParameterResponseException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.accounts.Par12Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Every GET of PAR-12 to Courses is counted, also the failures, which had only a WARN (#509, LIFE-02). */
class CourseLifeParametersFetchMetricsTest {

    private static final String COHORT = "7d8c8f6e-6dd8-4b74-9dc5-9d6d1c2f5e10";

    private final CourseLifeParametersClient client = mock(CourseLifeParametersClient.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final Par12Metrics metrics = new Par12Metrics(registry);
    private final CourseLifeParametersService service = new CourseLifeParametersService(client, metrics,
            Duration.ofSeconds(60), Clock.fixed(Instant.parse("2026-11-19T12:00:00Z"), ZoneOffset.UTC));

    @Test
    @DisplayName("the fetch series exist at 0 from startup, one per action and result")
    void registersTheFetchSeriesAtZero() {
        metrics.initializeCounters();

        assertThat(Par12Metrics.FETCH_METRIC).isEqualTo("accounting.par12.fetch");
        assertThat(registry.get(Par12Metrics.FETCH_METRIC).counters()).hasSize(6)
                .allMatch(counter -> counter.count() == 0);
    }

    @Test
    @DisplayName("a cache miss counts as cache_miss, and a hit asks nothing")
    void aCacheMissIsCounted() {
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 3));

        service.forCohort(COHORT);
        service.forCohort(COHORT);

        assertThat(count("cache_miss", "fetched")).isEqualTo(1);
    }

    @Test
    @DisplayName("the new account always asks: fresh")
    void aFreshReadIsCounted() {
        when(client.fetch(COHORT)).thenReturn(new LifeParameters(1, 3, 3));

        service.freshForCohort(COHORT);
        service.freshForCohort(COHORT);

        assertThat(count("fresh", "fetched")).isEqualTo(2);
    }

    @Test
    @DisplayName("Courses not answering counts as unavailable")
    void anUnavailableCoursesIsCounted() {
        when(client.fetch(COHORT)).thenThrow(new GatewayCallException(
                new Details(Reason.UNAVAILABLE, "Courses", "GET PAR-12", 503, "down"), null));

        assertThatThrownBy(() -> service.freshForCohort(COHORT)).isInstanceOf(LifeParametersUnavailableException.class);

        assertThat(count("fresh", "unavailable")).isEqualTo(1);
    }

    @Test
    @DisplayName("an answer that is not a valid PAR-12 counts as invalid")
    void anInvalidAnswerIsCounted() {
        when(client.fetch(COHORT)).thenThrow(new InvalidLifeParameterResponseException("bad", null,
                new IllegalArgumentException("bad")));

        assertThatThrownBy(() -> service.forCohort(COHORT)).isInstanceOf(LifeParametersUnavailableException.class);

        assertThat(count("cache_miss", "invalid")).isEqualTo(1);
    }

    private double count(String action, String result) {
        return registry.get(Par12Metrics.FETCH_METRIC).tag("action", action).tag("result", result).counter().count();
    }
}
