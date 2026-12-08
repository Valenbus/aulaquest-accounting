package ar.edu.utn.frc.tup.p4.configs;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Request id filter: the MDC carries the request id during the request and never
 * leaks after. traceId and spanId are the tracer's job (see HttpTracingTest).
 */
class TraceCorrelationFilterTest {

    private static final String REQUEST_ID = "req-7f3a";

    private final TraceCorrelationFilter filter = new TraceCorrelationFilter();

    @AfterEach
    void cleanUp() {
        MDC.clear();
    }

    @Test
    void theRequestIdIsInTheMdcWhileTheRestOfTheChainRuns() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Request-Id", REQUEST_ID);

        assertEquals(REQUEST_ID, requestIdSeenByTheChain(request));
    }

    @Test
    void aRequestWithoutRequestIdGetsOneSoItsLinesCanBeFound() throws Exception {
        String generated = requestIdSeenByTheChain(new MockHttpServletRequest());

        assertDoesNotThrow(() -> UUID.fromString(generated));
    }

    @Test
    void aBlankRequestIdCountsAsMissing() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Request-Id", "   ");

        assertDoesNotThrow(() -> UUID.fromString(requestIdSeenByTheChain(request)));
    }

    @Test
    void aHugeRequestIdIsCutSoItCannotBloatEveryLine() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Request-Id", "x".repeat(5000));

        assertEquals("x".repeat(128), requestIdSeenByTheChain(request));
    }

    @Test
    void theMdcIsClearedAfterTheRequestEvenWhenTheChainFails() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Request-Id", REQUEST_ID);
        FilterChain failing = (req, res) -> {
            throw new ServletException("downstream failure");
        };

        assertThrows(ServletException.class,
                () -> filter.doFilter(request, new MockHttpServletResponse(), failing));

        assertNull(MDC.get("requestId"));
    }

    private String requestIdSeenByTheChain(MockHttpServletRequest request) throws Exception {
        Map<String, String> seenByChain = new HashMap<>();
        filter.doFilter(request, new MockHttpServletResponse(),
                (req, res) -> seenByChain.put("requestId", MDC.get("requestId")));
        return seenByChain.get("requestId");
    }
}
