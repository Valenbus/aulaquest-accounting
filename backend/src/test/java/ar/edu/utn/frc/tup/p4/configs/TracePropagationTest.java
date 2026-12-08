package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelPropagator;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TracePropagation with a real tracer that nobody connected to the MDC, as
 * it is while the beans are being created: the ids of the log lines are set
 * by TracePropagation itself.
 */
class TracePropagationTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-00f067aa0ba902b7-01";

    private final SdkTracerProvider provider = SdkTracerProvider.builder().build();
    private final TracePropagation tracePropagation = unconnected(provider.get("test"));

    @AfterEach
    void cleanUp() {
        MDC.clear();
        provider.close();
    }

    @Test
    void theLogLinesCarryTheSpanAndTheMdcIsCleanAfterwards() {
        String[] seen = new String[2];

        tracePropagation.newTrace("outer", () -> read(seen));

        assertTrue(seen[0].matches("[0-9a-f]{32}"), seen[0]);
        assertTrue(seen[1].matches("[0-9a-f]{16}"), seen[1]);
        assertNull(MDC.get("traceId"));
        assertNull(MDC.get("spanId"));
    }

    @Test
    void aNestedSpanOfTheSameTraceLogsItsOwnSpanId() {
        String[] outer = new String[2];
        String[] inner = new String[2];
        String[] back = new String[2];

        tracePropagation.continueTrace(TRACEPARENT, "outer", () -> {
            read(outer);
            String traceparent = tracePropagation.currentTraceparent().orElseThrow();
            tracePropagation.continueTrace(traceparent, "inner", () -> read(inner));
            return read(back);
        });

        assertEquals(TRACE_ID, outer[0]);
        assertEquals(TRACE_ID, inner[0]);
        assertNotEquals(outer[1], inner[1], "the inner span must log its own spanId");
        assertEquals(outer[1], back[1], "the outer spanId comes back when the inner span ends");
        assertNull(MDC.get("spanId"));
    }

    @Test
    void aNestedNewTraceLogsItsOwnTraceAndTheOuterOneComesBack() {
        String[] outer = new String[2];
        String[] inner = new String[2];
        String[] back = new String[2];

        tracePropagation.newTrace("outer", () -> {
            read(outer);
            tracePropagation.newTrace("inner", () -> read(inner));
            read(back);
        });

        assertNotEquals(outer[0], inner[0], "a new trace must not log the trace around it");
        assertNotEquals(outer[1], inner[1]);
        assertEquals(outer[0], back[0]);
        assertEquals(outer[1], back[1]);
        assertNull(MDC.get("traceId"));
    }

    @Test
    void theOuterIdsComeBackWhenTheNestedWorkFails() {
        String[] outer = new String[2];
        String[] back = new String[2];

        tracePropagation.newTrace("outer", () -> {
            read(outer);
            assertThrows(IllegalStateException.class, () -> tracePropagation.newTrace("inner", () -> {
                throw new IllegalStateException("boom");
            }));
            read(back);
        });

        assertEquals(outer[0], back[0]);
        assertEquals(outer[1], back[1]);
        assertNull(MDC.get("traceId"));
    }

    private static String[] read(String[] target) {
        target[0] = MDC.get("traceId");
        target[1] = MDC.get("spanId");
        return target;
    }

    /** A tracer without the listener that copies the span to the MDC, the one Spring Boot adds later. */
    private static TracePropagation unconnected(Tracer otelTracer) {
        OtelTracer tracer = new OtelTracer(otelTracer, new OtelCurrentTraceContext(), event -> { });
        ContextPropagators propagators = ContextPropagators.create(W3CTraceContextPropagator.getInstance());
        return new TracePropagation(tracer, new OtelPropagator(propagators, otelTracer));
    }
}
