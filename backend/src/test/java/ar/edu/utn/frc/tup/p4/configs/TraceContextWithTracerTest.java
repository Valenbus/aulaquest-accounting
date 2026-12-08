package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TraceContext with the real tracer connected: the trace of an outbox row or of
 * a Kafka message is also the current context of the tracer, and the spans the
 * tracer starts by itself are visible through TraceContext.
 */
@SpringBootTest
@AutoConfigureTracing
class TraceContextWithTracerTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SENDER_SPAN_ID = "00f067aa0ba902b7";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-" + SENDER_SPAN_ID + "-01";

    @Autowired
    private TracePropagation tracePropagation;

    @Test
    void aTraceOpenedHereIsTheCurrentContextOfTheTracerAndIsForwardedUnchanged() {
        try (TraceContext.Scope ignored = TraceContext.open(TRACEPARENT)) {
            String fromTracer = tracePropagation.currentTraceparent().orElseThrow();

            assertTrue(fromTracer.startsWith("00-" + TRACE_ID + "-" + SENDER_SPAN_ID + "-"), fromTracer);
            assertEquals(TRACEPARENT, TraceContext.current().orElseThrow(), "forwarded exactly as it arrived");
            assertEquals(TRACE_ID, MDC.get("traceId"));
            assertEquals(SENDER_SPAN_ID, MDC.get("spanId"));
        }

        assertTrue(tracePropagation.currentTraceparent().isEmpty(), "the tracer is left without a context");
        assertTrue(TraceContext.current().isEmpty());
        assertNull(MDC.get("traceId"));
        assertNull(MDC.get("spanId"));
    }

    @Test
    void aSpanStartedInsideContinuesTheTraceThatWasOpened() {
        try (TraceContext.Scope ignored = TraceContext.open(TRACEPARENT)) {
            String[] inside = new String[2];
            tracePropagation.newTrace("unrelated", () -> inside[0] = TraceContext.current().orElseThrow());
            tracePropagation.continueTrace(TraceContext.current().orElseThrow(), "child",
                    () -> {
                        inside[1] = TraceContext.current().orElseThrow();
                    });

            assertTrue(!inside[0].contains(TRACE_ID), "a span of the tracer wins over what was opened: " + inside[0]);
            assertTrue(inside[1].startsWith("00-" + TRACE_ID + "-"), inside[1]);
            assertTrue(!inside[1].contains(SENDER_SPAN_ID), "the child has its own span id: " + inside[1]);
            assertEquals(TRACEPARENT, TraceContext.current().orElseThrow(), "back to the opened trace");
        }
    }

    @Test
    void theSpanTheTracerIsInIsTheCurrentTraceWhenNothingWasOpenedHere() {
        assertTrue(TraceContext.current().isEmpty());

        String[] inJob = new String[2];
        tracePropagation.newTrace("job", () -> {
            inJob[0] = TraceContext.current().orElse(null);
            inJob[1] = tracePropagation.currentTraceparent().orElse(null);
        });

        assertTrue(TraceContext.isValid(inJob[0]), String.valueOf(inJob[0]));
        assertEquals(inJob[1], inJob[0]);
    }

    @Test
    void openOnlyWithoutTraceLeavesNoTraceEvenInsideASpan() {
        String[] seen = new String[4];
        tracePropagation.newTrace("relay run", () -> {
            seen[0] = TraceContext.current().orElse(null);
            try (TraceContext.Scope ignored = TraceContext.openOnly(null)) {
                seen[1] = TraceContext.current().orElse(null);
                seen[2] = MDC.get("traceId");
            }
            seen[3] = TraceContext.current().orElse(null);
        });

        assertTrue(TraceContext.isValid(seen[0]));
        assertNull(seen[1], "a row without trace is not sent with the trace of the relay run");
        assertNull(seen[2]);
        assertEquals(seen[0], seen[3], "the run gets its trace back");
    }

    @Test
    void openOnlyWithATraceReplacesTheOneOfTheRun() {
        String[] seen = new String[2];
        tracePropagation.newTrace("relay run", () -> {
            try (TraceContext.Scope ignored = TraceContext.openOnly(TRACEPARENT)) {
                seen[0] = TraceContext.current().orElse(null);
                seen[1] = MDC.get("traceId");
            }
        });

        assertEquals(TRACEPARENT, seen[0]);
        assertEquals(TRACE_ID, seen[1]);
    }

    @Test
    void aScopeOfTracePropagationKeepsItsSpanOpenUntilItIsClosed() {
        Optional<String> inside;
        String traceIdInside;
        try (TraceContext.Scope ignored = tracePropagation.open(TRACEPARENT, "accounting.events process")) {
            inside = tracePropagation.currentTraceparent();
            traceIdInside = MDC.get("traceId");
        }

        assertTrue(inside.orElseThrow().startsWith("00-" + TRACE_ID + "-"), inside.toString());
        assertNotEquals(TRACEPARENT, inside.orElseThrow(), "it is a span of Accounting, child of the sender's");
        assertEquals(TRACE_ID, traceIdInside);
        assertTrue(tracePropagation.currentTraceparent().isEmpty());
        assertNull(MDC.get("traceId"));
    }

    @Test
    void aScopeOfTracePropagationWithoutTraceparentStartsANewTrace() {
        try (TraceContext.Scope ignored = tracePropagation.open(null, "accounting.events process")) {
            assertTrue(TraceContext.isValid(tracePropagation.currentTraceparent().orElse(null)));
        }
        assertTrue(tracePropagation.currentTraceparent().isEmpty());
    }
}
