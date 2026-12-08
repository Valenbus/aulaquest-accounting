package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.OtlpTracingConnectionDetails;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tracing over HTTP with the real application context: the Gateway trace is
 * continued, a request without trace gets one, and nothing is exported.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureTracing
class HttpTracingTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String GATEWAY_SPAN_ID = "00f067aa0ba902b7";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-" + GATEWAY_SPAN_ID + "-01";
    private static final String PROBE = "/api/accounting/public/trace-probe";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private TracePropagation tracePropagation;
    @Autowired
    private ApplicationContext context;

    @Test
    void theTraceOfTheGatewayContinuesInsideAccounting() throws Exception {
        String[] seen = probe(get(PROBE).header("traceparent", TRACEPARENT).header("X-Request-Id", "req-7f3a"));

        assertEquals(TRACE_ID, seen[0], "the trace must continue, not start again");
        assertTrue(seen[1].matches("[0-9a-f]{16}"), seen[1]);
        assertNotEquals(GATEWAY_SPAN_ID, seen[1], "Accounting works in its own span, child of the Gateway's");
        assertEquals("req-7f3a", seen[2]);
        assertTrue(seen[3].startsWith("00-" + TRACE_ID + "-" + seen[1] + "-"),
                "a call to the Gateway carries the same trace and Accounting's span: " + seen[3]);
    }

    @Test
    void aRequestWithoutTraceparentStartsATrace() throws Exception {
        String[] seen = probe(get(PROBE));

        assertTrue(seen[0].matches("[0-9a-f]{32}"), seen[0]);
        assertTrue(seen[1].matches("[0-9a-f]{16}"), seen[1]);
        assertFalse(seen[2].isBlank(), "a request id is generated when the Gateway sends none");
    }

    @Test
    void nothingOfTheRequestStaysInTheMdcAfterIt() throws Exception {
        probe(get(PROBE).header("traceparent", TRACEPARENT).header("X-Request-Id", "req-7f3a"));

        assertNull(MDC.get("traceId"));
        assertNull(MDC.get("spanId"));
        assertNull(MDC.get("requestId"));
        assertEquals(Optional.empty(), tracePropagation.currentTraceparent());
    }

    @Test
    void workThatArrivesWithATraceparentContinuesThatTrace() {
        String[] inside = tracePropagation.continueTrace(TRACEPARENT, "probe",
                () -> new String[] {MDC.get("traceId"), MDC.get("spanId")});

        assertEquals(TRACE_ID, inside[0]);
        assertNotEquals(GATEWAY_SPAN_ID, inside[1]);
        assertNull(MDC.get("traceId"), "the span is closed and the MDC is clean after the work");
    }

    @Test
    void workWithoutTraceparentOrWithABrokenOneRunsInANewTrace() {
        String fromNothing = tracePropagation.continueTrace(null, "probe", () -> MDC.get("traceId"));
        String fromGarbage = tracePropagation.continueTrace("not-a-trace", "probe", () -> MDC.get("traceId"));
        String[] atStartup = new String[1];
        tracePropagation.newTrace("probe", () -> atStartup[0] = MDC.get("traceId"));

        for (String traceId : new String[] {fromNothing, fromGarbage, atStartup[0]}) {
            assertTrue(traceId != null && traceId.matches("[0-9a-f]{32}"), traceId);
        }
        assertNotEquals(fromNothing, atStartup[0]);
    }

    @Test
    void spansAreNotExportedWhileNoCollectorIsConfigured() {
        assertTrue(context.getBeansOfType(OtlpTracingConnectionDetails.class).isEmpty(),
                "no OTLP endpoint without OTEL_EXPORTER_OTLP_ENDPOINT");
    }

    private String[] probe(org.springframework.test.web.servlet.RequestBuilder request) throws Exception {
        return mvc.perform(request).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString().split("\\|", -1);
    }

    /** Public probe (the only open prefix) that answers what the MDC and the tracer hold. */
    @TestConfiguration
    static class ProbeConfig {
        @Bean
        TraceProbeController traceProbeController(TracePropagation tracePropagation) {
            return new TraceProbeController(tracePropagation);
        }
    }

    @RestController
    static class TraceProbeController {
        private final TracePropagation tracePropagation;

        TraceProbeController(TracePropagation tracePropagation) {
            this.tracePropagation = tracePropagation;
        }

        @GetMapping(PROBE)
        String probe() {
            return MDC.get("traceId") + "|" + MDC.get("spanId") + "|" + MDC.get("requestId") + "|"
                    + tracePropagation.currentTraceparent().orElse("");
        }
    }
}
