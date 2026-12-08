package ar.edu.utn.frc.tup.p4.gateway;

import ar.edu.utn.frc.tup.p4.configs.GatewayClientConfig;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClientProperties;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.RestGatewayClient;
import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The read timeout of the Gateway client bounds the whole answer, not each read of the socket
 * (#509, API-01): a service that keeps sending a byte every now and then cannot hold the
 * request thread past the timeout. Runs the real client against a real local HTTP server.
 */
class GatewayClientTimeoutTest {

    private static final String ORGANIZATION = "11111111-1111-4111-8111-111111111111";
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration NEAR_THE_TIMEOUT = Duration.ofMillis(2500);
    private static final long BYTE_EVERY_MILLIS = 200;
    private static final int SLOW_BYTES = 20;

    private HttpServer server;
    private HttpClient httpClient;
    private RestGatewayClient client;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        // Headers right away, then the body one byte at a time: each read takes 200 ms, far
        // below the timeout, but the whole body takes 4 s.
        server.createContext("/slow-body", exchange -> slowBody(exchange, "\"", "\""));
        // The same as a JSON object: read as a Map or a record, Jackson 3 wraps the cut in
        // JacksonIOException and the converter in HttpMessageNotReadableException (review of #592).
        server.createContext("/slow-object", exchange -> slowBody(exchange, "{\"a\":\"", "\"}"));
        server.createContext("/broken-object", exchange -> {
            byte[] body = "{\"a\": nope}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();

        GatewayClientProperties properties = new GatewayClientProperties();
        properties.setUrl("http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort());
        properties.setReadTimeout(READ_TIMEOUT);
        GatewayClientConfig config = new GatewayClientConfig();
        httpClient = config.gatewayHttpClient(properties);
        RestClient restClient = config.gatewayRestClient(properties,
                new TracePropagation(Tracer.NOOP, Propagator.NOOP), httpClient);
        client = new RestGatewayClient(restClient, (audience, scopes, onBehalfOf, organizationId) -> "svc-token");
    }

    @AfterEach
    void stopServer() {
        httpClient.close();
        server.stop(0);
    }

    @Test
    @DisplayName("a body that arrives slowly fails as UNAVAILABLE once the whole answer passes the read timeout")
    void aSlowBodyIsCutAtTheReadTimeout() {
        assertCutAtTheTimeout("/slow-body", String.class);
    }

    @Test
    @DisplayName("a JSON body read as a Map that arrives slowly is also a cut, not a BAD_RESPONSE")
    void aSlowJsonObjectIsCutAtTheReadTimeout() {
        assertCutAtTheTimeout("/slow-object", Map.class);
    }

    @Test
    @DisplayName("a JSON body that arrives whole but malformed is still a BAD_RESPONSE")
    void aMalformedJsonObjectIsABadResponse() {
        GatewayCallException failure;
        try (OrganizationContext.Scope ignored = OrganizationContext.open(ORGANIZATION)) {
            failure = assertThrows(GatewayCallException.class,
                    () -> client.get(ServiceTarget.COURSES, "/broken-object", Map.class));
        }

        assertEquals(GatewayCallException.Reason.BAD_RESPONSE, failure.getReason(), failure.getMessage());
    }

    private void assertCutAtTheTimeout(String path, Class<?> responseType) {
        long started = System.nanoTime();
        GatewayCallException failure;
        try (OrganizationContext.Scope ignored = OrganizationContext.open(ORGANIZATION)) {
            failure = assertThrows(GatewayCallException.class,
                    () -> client.get(ServiceTarget.COURSES, path, responseType));
        }
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

        assertEquals(GatewayCallException.Reason.UNAVAILABLE, failure.getReason(), failure.getMessage());
        assertTrue(elapsed.compareTo(NEAR_THE_TIMEOUT) < 0,
                "cut near the 1 s timeout, not after the 4 s of body: " + elapsed);
    }

    private static void slowBody(HttpExchange exchange, String opening, String closing) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream body = exchange.getResponseBody()) {
            body.write(opening.getBytes(StandardCharsets.UTF_8));
            body.flush();
            for (int i = 0; i < SLOW_BYTES; i++) {
                Thread.sleep(BYTE_EVERY_MILLIS);
                body.write('a');
                body.flush();
            }
            body.write(closing.getBytes(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException closedByTheClient) {
            // The client gave up: that is the point of the test.
        }
    }
}
