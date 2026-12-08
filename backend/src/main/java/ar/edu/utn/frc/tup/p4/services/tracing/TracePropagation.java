package ar.edu.utn.frc.tup.p4.services.tracing;

import ar.edu.utn.frc.tup.p4.configs.TraceContext;
import io.micrometer.tracing.CurrentTraceContext;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Carries a trace across a hop the tracer cannot follow by itself: a row
 * that waits in the outbox, a Kafka header, a call to the Gateway. The W3C
 * traceparent is the only thing that travels; see docs/observability/tracing.md.
 */
@Component
@RequiredArgsConstructor
// CloseResource: the scopes opened here are closed by the scope that is returned.
@SuppressWarnings({"PMD.CommentSize", "PMD.CloseResource"})
public class TracePropagation implements TraceContext.TracerBridge {

    /** W3C header, and Kafka header, that carries the trace. */
    public static final String TRACEPARENT = "traceparent";

    /** MDC key of the trace id, the one the tracer and the log pattern use. */
    private static final String MDC_TRACE_ID = "traceId";

    /** MDC key of the span id, the one the tracer and the log pattern use. */
    private static final String MDC_SPAN_ID = "spanId";

    /** Tracer of the application. */
    private final Tracer tracer;

    /** Reads and writes the traceparent in the configured format (W3C). */
    private final Propagator propagator;

    /**
     * Connects this tracer to TraceContext, the static entry point the outbox,
     * the relay and the Kafka consumers use: from here on the trace of a row or
     * of a message is also the current context of the tracer.
     */
    @PostConstruct
    public void connectTraceContext() {
        TraceContext.connect(this);
    }

    /**
     * Traceparent of the work running now, to save it or send it.
     * @return the traceparent, or empty when nothing is being traced
     */
    @Override
    public Optional<String> currentTraceparent() {
        Span span = tracer.currentSpan();
        if (span == null) {
            return Optional.empty();
        }
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(span.context(), carrier, Map::put);
        return Optional.ofNullable(carrier.get(TRACEPARENT));
    }

    /**
     * Runs the action in a span that continues the traceparent, if valid.
     * @param traceparent traceparent that arrived with the work, or null
     * @param spanName name of the span, without ids
     * @param action work to run inside the span
     * @param <T> result type
     * @return what the action returns
     */
    public <T> T continueTrace(String traceparent, String spanName, Supplier<T> action) {
        return inSpan(childOf(traceparent).name(spanName).start(), action);
    }

    /**
     * Same as the other continueTrace, for work that returns nothing.
     * @param traceparent traceparent that arrived with the work, or null
     * @param spanName name of the span, without ids
     * @param action work to run inside the span
     */
    public void continueTrace(String traceparent, String spanName, Runnable action) {
        inSpan(childOf(traceparent).name(spanName).start(), () -> {
            action.run();
            return null;
        });
    }

    /**
     * Starts a span that continues the traceparent, if valid, and leaves it
     * open until the returned scope is closed. For work that begins and ends
     * in two different calls (a Kafka RecordInterceptor), where the action
     * cannot be wrapped in a lambda. Close it in the same thread.
     * @param traceparent traceparent that arrived with the work, or null
     * @param spanName name of the span, without ids
     * @return the scope that ends the span
     */
    public TraceContext.Scope open(String traceparent, String spanName) {
        Span span = childOf(traceparent).name(spanName).start();
        Tracer.SpanInScope inScope = tracer.withSpan(span);
        return () -> {
            try {
                inScope.close();
            } finally {
                span.end();
            }
        };
    }

    /**
     * Makes a trace that came from outside the current context of the tracer,
     * without starting a span: used by TraceContext.
     * @param traceId trace id, 32 hex
     * @param spanId id of the span that sent the work, 16 hex
     * @param sampled sampled flag of the traceparent
     * @return the scope that puts back what was current before
     */
    @Override
    public TraceContext.Scope attach(String traceId, String spanId, boolean sampled) {
        CurrentTraceContext.Scope scope = tracer.currentTraceContext().newScope(
                tracer.traceContextBuilder().traceId(traceId).spanId(spanId).sampled(sampled).build());
        return scope::close;
    }

    /**
     * Leaves the tracer without a current context: used by TraceContext. The
     * Micrometer API cannot clear the context of the OpenTelemetry bridge
     * (a null scope keeps the current span), so this goes to OpenTelemetry.
     * @return the scope that puts back what was current before
     */
    @Override
    public TraceContext.Scope detach() {
        io.opentelemetry.context.Scope scope = io.opentelemetry.context.Context.root().makeCurrent();
        return scope::close;
    }

    private Span.Builder childOf(String traceparent) {
        return traceparent == null || traceparent.isBlank()
                ? tracer.spanBuilder().setNoParent()
                : propagator.extract(Map.of(TRACEPARENT, traceparent.trim()), Map::get);
    }

    /**
     * Runs the action in a span of its own trace: work nobody asked for
     * from outside, like a task at startup.
     * @param spanName name of the span, without ids
     * @param action work to run inside the span
     */
    public void newTrace(String spanName, Runnable action) {
        inSpan(tracer.spanBuilder().setNoParent().name(spanName).start(), () -> {
            action.run();
            return null;
        });
    }

    private <T> T inSpan(Span span, Supplier<T> action) {
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            return withLogCorrelation(span, action);
        } catch (RuntimeException failure) {
            span.error(failure);
            throw failure;
        } finally {
            span.end();
        }
    }

    // The tracer copies the span to the MDC by itself, but Spring Boot connects that
    // only once the context is refreshed. Work that runs earlier (a load while the
    // beans are being created) would log without traceId: here the ids are set, and
    // removed afterwards, only when the tracer has not done it. "Done" means the MDC
    // holds the ids of this very span: ids of an outer span (a nested call, still
    // before the tracer is connected) are replaced, and put back afterwards.
    private <T> T withLogCorrelation(Span span, Supplier<T> action) {
        String traceId = span.context().traceId();
        String spanId = span.context().spanId();
        String outerTraceId = MDC.get(MDC_TRACE_ID);
        String outerSpanId = MDC.get(MDC_SPAN_ID);
        if (traceId.equals(outerTraceId) && spanId.equals(outerSpanId)) {
            return action.get();
        }
        MDC.put(MDC_TRACE_ID, traceId);
        MDC.put(MDC_SPAN_ID, spanId);
        try {
            return action.get();
        } finally {
            restore(MDC_TRACE_ID, outerTraceId);
            restore(MDC_SPAN_ID, outerSpanId);
        }
    }

    private static void restore(String key, String outerValue) {
        if (outerValue == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, outerValue);
        }
    }
}
