package ar.edu.utn.frc.tup.p4.configs;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The trace in the MDC: only W3C values get in, and closing a scope leaves the MDC as it was. */
class TraceContextTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN_ID = "00f067aa0ba902b7";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-" + SPAN_ID + "-01";
    private static final String OTHER = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    @DisplayName("Abrir una traza pone traceparent, traceId y spanId, y cerrarla los saca")
    void openPutsTheTraceAndCloseTakesItOut() {
        TraceContext.Scope scope = TraceContext.open(TRACEPARENT);
        try (scope) {
            assertEquals(TRACEPARENT, MDC.get("traceparent"));
            assertEquals(TRACE_ID, MDC.get("traceId"));
            assertEquals(SPAN_ID, MDC.get("spanId"));
            assertEquals(TRACEPARENT, TraceContext.current().orElseThrow());
        }

        assertNull(MDC.get("traceparent"));
        assertNull(MDC.get("traceId"));
        assertNull(MDC.get("spanId"));
        assertTrue(TraceContext.current().isEmpty());
    }

    @Test
    @DisplayName("Cerrar una traza anidada devuelve la de afuera, sin tocar otras claves del MDC")
    void closingANestedScopeRestoresTheOuterTrace() {
        MDC.put("requestId", "req-1");
        TraceContext.Scope outer = TraceContext.open(TRACEPARENT);
        try (outer) {
            TraceContext.Scope inner = TraceContext.open(OTHER);
            try (inner) {
                assertEquals(OTHER, TraceContext.current().orElseThrow());
            }
            assertEquals(TRACEPARENT, TraceContext.current().orElseThrow());
            assertEquals(TRACE_ID, MDC.get("traceId"));
        }
        assertEquals("req-1", MDC.get("requestId"), "la traza no es duena del requestId");
    }

    @Test
    @DisplayName("Un valor nulo, vacio o que no es W3C no cambia el MDC")
    void invalidValuesChangeNothing() {
        TraceContext.Scope outer = TraceContext.open(TRACEPARENT);
        try (outer) {
            for (String invalid : new String[] {null, "", "not-a-trace\nINFO forged line",
                "00-00000000000000000000000000000000-00f067aa0ba902b7-01",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01",
                "ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
                "00-4BF92F3577B34DA6A3CE929D0E0E4736-00f067aa0ba902b7-01"}) {
                TraceContext.Scope ignored = TraceContext.open(invalid);
                try (ignored) {
                    assertEquals(TRACEPARENT, MDC.get("traceparent"), String.valueOf(invalid));
                }
                assertFalse(TraceContext.isValid(invalid), String.valueOf(invalid));
            }
            assertEquals(TRACEPARENT, MDC.get("traceparent"), "cerrar un alcance vacio no borra la traza vigente");
        }
    }

    @Test
    @DisplayName("Los espacios alrededor de un traceparent valido no lo invalidan")
    void surroundingSpacesAreTrimmed() {
        TraceContext.Scope scope = TraceContext.open("  " + TRACEPARENT + " ");
        try (scope) {
            assertEquals(TRACEPARENT, TraceContext.current().orElseThrow());
        }
    }

    @Test
    @DisplayName("current() ignora un valor del MDC que no es W3C, aunque alguien lo haya puesto a mano")
    void currentIgnoresAnInvalidValueInTheMdc() {
        MDC.put("traceparent", "basura");

        assertTrue(TraceContext.current().isEmpty());
    }
}
