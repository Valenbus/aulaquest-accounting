package ar.edu.utn.frc.tup.p4.configs;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The name and the tags are the contract with Grafana. */
class AnalyticReadMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AnalyticReadMetrics metrics = new AnalyticReadMetrics(registry);

    @Test
    void nameAndTags() {
        metrics.countRejection(AnalyticReadMetrics.Reason.TIMEOUT);

        assertEquals("accounting.analytics.rejected", AnalyticReadMetrics.REJECTED);
        assertEquals(1, registry.get(AnalyticReadMetrics.REJECTED).tag("reason", "timeout").counter().count());
        assertEquals(1, registry.get(AnalyticReadMetrics.REJECTED).tag("reason", "timeout").counter().getId()
                .getTags().size());
    }

    @Test
    void everyReasonStartsAtZero() {
        metrics.initializeMeters();

        for (String reason : new String[] {"busy", "timeout"}) {
            assertEquals(0, registry.get(AnalyticReadMetrics.REJECTED).tag("reason", reason).counter().count(), reason);
        }
        assertEquals(2, registry.get(AnalyticReadMetrics.REJECTED).counters().size());
    }
}
