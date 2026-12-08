package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.services.impl.challenges.StaleReservationMetrics.Result;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** accounting.challenges.stale.reservations: name, tags and series. */
class StaleReservationMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final StaleReservationMetrics metrics = new StaleReservationMetrics(registry);

    private double count(String result) {
        return registry.get(StaleReservationMetrics.STALE_RESERVATIONS).tag("result", result).counter().count();
    }

    @Test
    void everySeriesExistsAtZeroWithOnlyTheResultTag() {
        Set<String> series = registry.get(StaleReservationMetrics.STALE_RESERVATIONS).counters().stream()
                .map(counter -> counter.getId().getTag("result"))
                .collect(Collectors.toSet());

        assertEquals("accounting.challenges.stale.reservations", StaleReservationMetrics.STALE_RESERVATIONS);
        assertEquals(Set.of("released", "kept", "nothing_to_release", "failed", "organization_failed",
                "engine_unanswered"), series);
        registry.get(StaleReservationMetrics.STALE_RESERVATIONS).counters()
                .forEach(counter -> assertEquals(1, counter.getId().getTags().size(), "never an id"));
    }

    @Test
    void eachResultCountsOnItsOwnSeries() {
        double kept = count("kept");

        metrics.count(Result.RELEASED);
        metrics.count(Result.RELEASED);
        metrics.count(Result.FAILED);
        metrics.count(Result.ORGANIZATION_FAILED);
        metrics.count(Result.ENGINE_UNANSWERED);

        assertEquals(1, count("engine_unanswered"), "apart from our own errors");
        assertEquals(2, count("released"));
        assertEquals(1, count("failed"));
        assertEquals(1, count("organization_failed"), "one per organization, apart from the attempts");
        assertEquals(kept, count("kept"), "an untouched series does not move");
        assertEquals(5, registry.get(StaleReservationMetrics.STALE_RESERVATIONS).counters().stream()
                .mapToDouble(Counter::count).sum());
    }
}
