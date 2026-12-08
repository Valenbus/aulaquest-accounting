package ar.edu.utn.frc.tup.p4.configs;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Puts the request id in the MDC so every log line of the request carries it
 * (see {@code log4j2-spring.xml}). traceId and spanId are not set here: the
 * tracer continues the gateway traceparent and fills them. Runs before the
 * security chain, so rejected requests are logged with their request id too.
 * Identity is not handled here: that is {@link GatewayIdentityFilter}'s job.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceCorrelationFilter extends OncePerRequestFilter {

    /** Header carrying the gateway-assigned request identifier. */
    private static final String HEADER_REQUEST_ID = "X-Request-Id";
    /**
     * MDC key printed by the log pattern for {@link #HEADER_REQUEST_ID}. The
     * error body reads it too, so a reported error can be found in the logs.
     */
    public static final String MDC_REQUEST_ID = "requestId";
    /** Longest request id kept: a huge header must not bloat every line. */
    private static final int MAX_REQUEST_ID_LENGTH = 128;

    /**
     * Stateless filter; no fields to initialize. Declared explicitly only
     * because AtLeastOneConstructor requires it; UnnecessaryConstructor and
     * UncommentedEmptyConstructor otherwise object to the resulting empty
     * body, an unavoidable conflict between those three rules for a
     * stateless class.
     */
    @SuppressWarnings({"PMD.UnnecessaryConstructor", "PMD.UncommentedEmptyConstructor"})
    public TraceCorrelationFilter() {
    }

    /**
     * Sets the request id in the MDC for the chain and always clears it after.
     * @param request incoming HTTP request
     * @param response outgoing HTTP response
     * @param filterChain remaining filter chain
     * @throws ServletException propagated from the rest of the chain
     * @throws IOException propagated from the rest of the chain
     */
    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        MDC.put(MDC_REQUEST_ID, requestId(request.getHeader(HEADER_REQUEST_ID)));
        try {
            filterChain.doFilter(request, response);
        } finally {
            // Server threads are pooled: never let one request's id leak into the next one.
            MDC.remove(MDC_REQUEST_ID);
        }
    }

    // The Gateway always sends one; a request that skipped it still gets an id.
    private String requestId(String header) {
        if (header == null || header.isBlank()) {
            return UUID.randomUUID().toString();
        }
        String trimmed = header.trim();
        return trimmed.length() > MAX_REQUEST_ID_LENGTH ? trimmed.substring(0, MAX_REQUEST_ID_LENGTH) : trimmed;
    }
}
