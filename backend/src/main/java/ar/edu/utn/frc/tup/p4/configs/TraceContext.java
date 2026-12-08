package ar.edu.utn.frc.tup.p4.configs;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.MDC;

// The outbox, the relay and the Kafka consumers go through here. Since S2 the
// tracer is the source of truth: the application connects it (TracePropagation)
// and this class makes every trace it opens the current context of the tracer
// too. Without a tracer (a unit test, or before the application starts) it
// works on the MDC alone, with the same results for its callers.
/**
 * W3C trace context of the current work: the one a row of the outbox or a
 * Kafka message brought, or the one the tracer is following. Every log line
 * carries its traceId and spanId. Only a valid traceparent is ever stored.
 */
// CloseResource: the scopes opened here are closed by the scope that is returned.
@SuppressWarnings({"PMD.CommentSize", "PMD.CloseResource"})
public final class TraceContext {

    /** Name of the trace header, in HTTP and in Kafka. */
    public static final String HEADER = "traceparent";

    /** MDC key of the raw traceparent, forwarded as is to the next hop. */
    private static final String MDC_TRACEPARENT = "traceparent";

    /** MDC key printed by the log pattern: trace id of the traceparent. */
    private static final String MDC_TRACE_ID = "traceId";

    /** MDC key printed by the log pattern: span id of the traceparent. */
    private static final String MDC_SPAN_ID = "spanId";

    /**
     * W3C traceparent: version, trace id (32 hex), parent span id (16 hex) and
     * flags. Version ff and all-zero ids are invalid in the spec.
     */
    private static final Pattern FORMAT = Pattern.compile(
            "(?!ff)[0-9a-f]{2}-((?!0{32})[0-9a-f]{32})-((?!0{16})[0-9a-f]{16})-([0-9a-f]{2})");

    /** Group of FORMAT with the flags. */
    private static final int FLAGS_GROUP = 3;

    /** Where the trace id starts in a traceparent, after the version. */
    private static final int IDS_START = 3;

    /** Length of "traceId-spanId" in a traceparent. */
    private static final int IDS_LENGTH = 49;

    /** Radix of the flags of a traceparent. */
    private static final int HEX = 16;

    /** Scope that changes nothing. */
    private static final Scope NOTHING = () -> { };

    /** Tracer of the application, or null while none is connected. */
    private static volatile TracerBridge tracer;

    private TraceContext() {
        // Static helpers only.
    }

    /**
     * Tells whether a value is a W3C traceparent.
     * @param traceparent value to check, may be null
     * @return true if it can be propagated and logged
     */
    public static boolean isValid(String traceparent) {
        return traceparent != null && FORMAT.matcher(traceparent).matches();
    }

    /**
     * Connects the tracer of the application. From then on the traces opened
     * here are also the current context of the tracer, and current() sees the
     * spans the tracer starts by itself (HTTP, scheduled jobs).
     * @param bridge the tracer, or null to go back to the MDC alone
     */
    public static void connect(TracerBridge bridge) {
        tracer = bridge;
    }

    /**
     * Trace of the current work, if it has a valid one. Inside a scope opened
     * here it is the traceparent that was given, unchanged; otherwise it is
     * the span the tracer is in.
     * @return the traceparent to store or forward, or empty
     */
    public static Optional<String> current() {
        String opened = MDC.get(MDC_TRACEPARENT);
        TracerBridge bridge = tracer;
        String traced = bridge == null ? null : bridge.currentTraceparent().orElse(null);
        if (!isValid(traced)) {
            return isValid(opened) ? Optional.of(opened) : Optional.empty();
        }
        // If the tracer moved on to a span of its own, what was opened here is no longer current.
        boolean stillCurrent = isValid(opened) && opened.regionMatches(IDS_START, traced, IDS_START, IDS_LENGTH);
        return Optional.of(stillCurrent ? opened : traced);
    }

    /**
     * Puts a trace in the MDC until the returned scope is closed. A null or
     * invalid value changes nothing. Closing restores what was there before,
     * as absolute values: nested scopes must be closed in reverse order, or
     * closing the inner one late brings back the trace of the outer one.
     * @param traceparent trace to continue, may be null
     * @return the scope to close, ideally with try-with-resources
     */
    public static Scope open(String traceparent) {
        String candidate = traceparent == null ? null : traceparent.trim();
        Matcher matcher = candidate == null ? null : FORMAT.matcher(candidate);
        if (matcher == null || !matcher.matches()) {
            return NOTHING;
        }
        Scope restore = snapshot();
        TracerBridge bridge = tracer;
        boolean sampled = (Integer.parseInt(matcher.group(FLAGS_GROUP), HEX) & 1) == 1;
        Scope attached = bridge == null ? NOTHING : bridge.attach(matcher.group(1), matcher.group(2), sampled);
        MDC.put(MDC_TRACEPARENT, candidate);
        MDC.put(MDC_TRACE_ID, matcher.group(1));
        MDC.put(MDC_SPAN_ID, matcher.group(2));
        return () -> {
            attached.close();
            restore.close();
        };
    }

    /**
     * Like open, but a null or invalid value means "no trace": until the scope
     * is closed the current work has exactly this trace, or none, whatever was
     * there before. The relay uses it, so a row without trace is not sent with
     * the trace of the run that publishes it.
     * @param traceparent trace of the work, may be null
     * @return the scope to close, ideally with try-with-resources
     */
    public static Scope openOnly(String traceparent) {
        if (traceparent != null && isValid(traceparent.trim())) {
            return open(traceparent);
        }
        Scope restore = snapshot();
        TracerBridge bridge = tracer;
        Scope detached = bridge == null ? NOTHING : bridge.detach();
        MDC.remove(MDC_TRACEPARENT);
        MDC.remove(MDC_TRACE_ID);
        MDC.remove(MDC_SPAN_ID);
        return () -> {
            detached.close();
            restore.close();
        };
    }

    private static Scope snapshot() {
        String traceparent = MDC.get(MDC_TRACEPARENT);
        String traceId = MDC.get(MDC_TRACE_ID);
        String spanId = MDC.get(MDC_SPAN_ID);
        return () -> {
            restore(MDC_TRACEPARENT, traceparent);
            restore(MDC_TRACE_ID, traceId);
            restore(MDC_SPAN_ID, spanId);
        };
    }

    private static void restore(String key, String previous) {
        if (previous == null) {
            MDC.remove(key);
        } else {
            MDC.put(key, previous);
        }
    }

    /**
     * What this class needs from the tracer of the application. Implemented by
     * TracePropagation; nobody else should need it.
     */
    public interface TracerBridge {

        /**
         * Traceparent of the span the tracer is in.
         * @return the traceparent, or empty when nothing is being traced
         */
        Optional<String> currentTraceparent();

        /**
         * Makes a trace that came from outside the current context of the
         * tracer, without starting a span.
         * @param traceId trace id, 32 hex
         * @param spanId id of the span that sent the work, 16 hex
         * @param sampled sampled flag of the traceparent
         * @return the scope that puts back what was current before
         */
        Scope attach(String traceId, String spanId, boolean sampled);

        /**
         * Leaves the tracer without a current context.
         * @return the scope that puts back what was current before
         */
        Scope detach();
    }

    /**
     * The time a trace stays as the current one. Closing it never throws.
     */
    @FunctionalInterface
    public interface Scope extends AutoCloseable {

        /**
         * Restores the MDC as it was before the scope was opened.
         */
        @Override
        void close();
    }
}
