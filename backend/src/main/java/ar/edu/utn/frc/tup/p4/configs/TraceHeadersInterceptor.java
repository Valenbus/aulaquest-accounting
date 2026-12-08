package ar.edu.utn.frc.tup.p4.configs;

import java.io.IOException;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Copies the trace of the current work to every call to the Gateway, so the
 * hop to another service keeps the same trace and X-Request-Id. The
 * traceparent comes from the tracer, so it also works outside HTTP.
 */
@RequiredArgsConstructor
public final class TraceHeadersInterceptor implements ClientHttpRequestInterceptor {

    /** W3C trace header. */
    private static final String TRACEPARENT = "traceparent";

    /** Request id header the Gateway generates and propagates. */
    private static final String REQUEST_ID_HEADER = "X-Request-Id";

    /** MDC key where TraceCorrelationFilter keeps the request id. */
    private static final String MDC_REQUEST_ID = "requestId";

    /** Traceparent of the work running now, empty when nothing is traced. */
    private final Supplier<Optional<String>> currentTraceparent;

    /**
     * Adds the trace headers that are present and sends the request.
     * @param request outgoing request
     * @param body request body
     * @param execution rest of the chain
     * @return the answer
     * @throws IOException if the call fails
     */
    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        copy(request, TRACEPARENT, currentTraceparent.get().orElse(null));
        copy(request, REQUEST_ID_HEADER, MDC.get(MDC_REQUEST_ID));
        return execution.execute(request, body);
    }

    private static void copy(HttpRequest request, String header, String value) {
        if (value != null && !value.isBlank()) {
            request.getHeaders().set(header, value);
        }
    }
}
