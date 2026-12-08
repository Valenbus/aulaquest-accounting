package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelayTrigger;
import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelPropagator;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OutboxRelayTrigger (tpi-market#358): despierta al relay cuando confirma la
 * transaccion que escribio el outbox, en su propio hilo y en su propia traza,
 * y nunca si se revierte o si no hay transaccion.
 */
class OutboxRelayTriggerTest {

    /** Cuanto se espera que el hilo del disparador llegue a correr. */
    private static final long WAIT_MILLIS = 2000;

    /** Cuanto se espera para afirmar que algo no paso. */
    private static final long QUIET_MILLIS = 300;

    private final OutboxRelay relay = mock(OutboxRelay.class);

    private final SdkTracerProvider tracerProvider = SdkTracerProvider.builder().build();

    private final OutboxRelayTrigger trigger =
            new OutboxRelayTrigger(relay, tracing(tracerProvider), Duration.ofSeconds(5));

    /** Un tracer real, como en TracePropagationTest: las lineas de log llevan sus ids. */
    private static TracePropagation tracing(SdkTracerProvider provider) {
        Tracer otelTracer = provider.get("test");
        OtelTracer tracer = new OtelTracer(otelTracer, new OtelCurrentTraceContext(), event -> { });
        ContextPropagators propagators = ContextPropagators.create(W3CTraceContextPropagator.getInstance());
        return new TracePropagation(tracer, new OtelPropagator(propagators, otelTracer));
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        trigger.destroy();
        tracerProvider.close();
        MDC.clear();
    }

    /** Lo que Spring hace en una transaccion: junta los avisos que registra la escritura. */
    private static List<TransactionSynchronization> writeInATransaction(Runnable writes) {
        TransactionSynchronizationManager.initSynchronization();
        try {
            writes.run();
            return TransactionSynchronizationManager.getSynchronizations();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /** Una transaccion que escribe el outbox y confirma. */
    private void commitAWrite() {
        writeInATransaction(trigger::publishAfterCommit).forEach(TransactionSynchronization::afterCommit);
    }

    @Test
    @DisplayName("Una transaccion que escribe dos filas despierta al relay una vez, recien al confirmar")
    void aCommittedTransactionWakesTheRelayOnce() {
        List<TransactionSynchronization> registered = writeInATransaction(() -> {
            trigger.publishAfterCommit();
            trigger.publishAfterCommit();
        });

        assertEquals(1, registered.size(), "one wake per transaction, not one per row");
        verify(relay, after(QUIET_MILLIS).never()).publishPending();

        registered.forEach(TransactionSynchronization::afterCommit);

        verify(relay, timeout(WAIT_MILLIS)).publishPending();
        verify(relay, after(QUIET_MILLIS).times(1)).publishPending();
    }

    @Test
    @DisplayName("Una transaccion revertida no despierta al relay")
    void aRolledBackTransactionDoesNotWakeTheRelay() {
        List<TransactionSynchronization> registered = writeInATransaction(trigger::publishAfterCommit);

        registered.forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verify(relay, after(QUIET_MILLIS).never()).publishPending();
    }

    @Test
    @DisplayName("Sin transaccion no despierta al relay: antes del commit la corrida no veria la fila")
    void withoutATransactionItDoesNotWakeTheRelay() {
        assertDoesNotThrow(trigger::publishAfterCommit);

        verify(relay, after(QUIET_MILLIS).never()).publishPending();
    }

    @Test
    @DisplayName("El relay corre en el hilo propio del disparador y en una traza propia")
    void theRelayRunsOnItsOwnThreadAndTrace() {
        AtomicReference<String> runner = new AtomicReference<>();
        AtomicReference<String> traceId = new AtomicReference<>();
        when(relay.publishPending()).thenAnswer(call -> {
            runner.set(Thread.currentThread().getName());
            traceId.set(MDC.get("traceId"));
            return 0;
        });

        commitAWrite();

        verify(relay, timeout(WAIT_MILLIS)).publishPending();
        assertEquals(OutboxRelayTrigger.THREAD_NAME, runner.get());
        assertNotNull(traceId.get(), "the run has its own trace, like a scheduled one");
        assertTrue(traceId.get().matches("[0-9a-f]{32}"), traceId.get());
    }

    @Test
    @DisplayName("Los avisos que llegan mientras el relay corre se juntan en una sola corrida mas")
    void wakesDuringARunCollapseIntoOneMoreRun() throws InterruptedException {
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(relay.publishPending()).thenAnswer(call -> {
            running.countDown();
            release.await(WAIT_MILLIS, TimeUnit.MILLISECONDS);
            return 0;
        }).thenReturn(0);

        commitAWrite();
        assertTrue(running.await(WAIT_MILLIS, TimeUnit.MILLISECONDS), "the first run never started");
        for (int commit = 0; commit < 5; commit++) {
            commitAWrite();
        }
        release.countDown();

        verify(relay, timeout(WAIT_MILLIS).times(2)).publishPending();
        verify(relay, after(QUIET_MILLIS).times(2)).publishPending();
    }

    @Test
    @DisplayName("Una falla del relay queda en un WARN con traza y no frena los avisos siguientes")
    void aFailingRunIsLoggedWithItsTraceAndTheNextWakeStillRuns() {
        when(relay.publishPending()).thenThrow(new IllegalStateException("base caida")).thenReturn(0);

        List<LogCapture.Line> warnings;
        try (LogCapture log = LogCapture.start(OutboxRelayTrigger.class, Level.WARN)) {
            commitAWrite();
            verify(relay, timeout(WAIT_MILLIS)).publishPending();
            commitAWrite();
            verify(relay, timeout(WAIT_MILLIS).times(2)).publishPending();
            warnings = log.lines(Level.WARN);
        }

        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).message().contains("proxima corrida por tiempo"), warnings.get(0).message());
        assertNotNull(warnings.get(0).traceId(), "the WARN can be followed like any other line");
    }

    @Test
    @DisplayName("Apagado, el disparador ignora los avisos sin fallar")
    void afterShutdownWakesAreIgnored() {
        trigger.destroy();

        assertDoesNotThrow(this::commitAWrite);

        verify(relay, after(QUIET_MILLIS).never()).publishPending();
    }
}
