package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.services.accounts.Par12Metrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** PAR-12 low-cardinality cache counters. */
class Par12MetricsTest {
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final Par12Metrics observability = new Par12Metrics(registry);

    @Test
    void countersExistBeforeTheFirstRead() {
        observability.initializeCounters();

        assertEquals(0.0, cacheCount("hit"));
        assertEquals(0.0, cacheCount("miss"));
        assertEquals(0.0, cacheCount("refresh"));
    }

    @Test
    void cacheCounterUsesOnlyItsThreeFixedResults() {
        observability.cache(Par12Metrics.CacheResult.HIT);
        observability.cache(Par12Metrics.CacheResult.MISS);
        observability.cache(Par12Metrics.CacheResult.REFRESH);

        assertEquals(1.0, cacheCount("hit"));
        assertEquals(1.0, cacheCount("miss"));
        assertEquals(1.0, cacheCount("refresh"));
    }

    private double cacheCount(String result) {
        Counter counter = registry.find(Par12Metrics.CACHE_METRIC).tag("result", result).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
