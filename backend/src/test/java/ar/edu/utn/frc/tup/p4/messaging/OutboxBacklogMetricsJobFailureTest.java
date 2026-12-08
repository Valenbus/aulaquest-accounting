package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.repositories.messaging.JpaOutboxEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxBacklogMetricsJob;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxBacklogReading;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxBacklogState;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Si MySQL no contesta, el job de metricas del outbox no tumba el scheduler y
 * los gauges quedan con la ultima lectura buena, en vez de caer a cero y
 * esconder un backlog. OutboxBacklogMetricsJobTest cubre las consultas reales.
 */
class OutboxBacklogMetricsJobFailureTest {

    private final JpaOutboxEventRepository repository = mock(JpaOutboxEventRepository.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final OutboxBacklogState state = new OutboxBacklogState();
    private final OutboxBacklogMetricsJob job = new OutboxBacklogMetricsJob(repository,
            new MessagingMetrics(registry), state);

    private double gauge(String name) {
        return registry.get(name).gauge().value();
    }

    @Test
    @DisplayName("Una base caida deja un WARN y los gauges con la ultima lectura, no en cero")
    void databaseFailureKeepsTheLastReading() {
        when(repository.countByPublishedAtIsNull()).thenReturn(7L)
                .thenThrow(new DataAccessResourceFailureException("Communications link failure"));
        when(repository.findOldestPendingAgeSeconds()).thenReturn(120L);
        job.refresh();

        List<LogCapture.Line> warnings;
        try (LogCapture log = LogCapture.start(OutboxBacklogMetricsJob.class, Level.WARN)) {
            assertDoesNotThrow(job::refresh, "a failing refresh never kills the scheduler thread");
            warnings = log.lines(Level.WARN);
        }

        assertEquals(7, gauge(MessagingMetrics.OUTBOX_PENDING));
        assertEquals(120, gauge(MessagingMetrics.OUTBOX_OLDEST_PENDING_AGE));
        OutboxBacklogReading kept = state.latest().orElseThrow();
        assertEquals(7, kept.pending(), "the health keeps the last good reading, never a zero");
        assertEquals(120, kept.oldestPendingAgeSeconds());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).message().contains("Communications link failure"), warnings.get(0).message());
    }

    @Test
    @DisplayName("Una antiguedad negativa (reloj de MySQL adelantado) se informa como cero")
    void negativeAgeIsReportedAsZero() {
        when(repository.countByPublishedAtIsNull()).thenReturn(1L);
        when(repository.findOldestPendingAgeSeconds()).thenReturn(-3L);

        job.refresh();

        assertEquals(0, gauge(MessagingMetrics.OUTBOX_OLDEST_PENDING_AGE));
        assertEquals(0, state.latest().orElseThrow().oldestPendingAgeSeconds());
    }

    @Test
    @DisplayName("Si la base falla desde el arranque, no queda ninguna lectura para el health")
    void failureBeforeAnyReadingLeavesNoReading() {
        when(repository.countByPublishedAtIsNull())
                .thenThrow(new DataAccessResourceFailureException("Communications link failure"));

        try (LogCapture ignored = LogCapture.start(OutboxBacklogMetricsJob.class, Level.WARN)) {
            job.refresh();
        }

        assertTrue(state.latest().isEmpty(), "without a good reading the health reports UNKNOWN");
    }
}
