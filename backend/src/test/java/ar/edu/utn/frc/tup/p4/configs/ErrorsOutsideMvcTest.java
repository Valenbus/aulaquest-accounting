package ar.edu.utn.frc.tup.p4.configs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * API-04: an error that never reaches Spring MVC (the firewall of Spring Security
 * rejects the URL, or the container answers with its error page) still answers
 * ErrorApi, with the code of the common contract and the request_id. Needs a real
 * server: MockMvc does not go through the firewall nor the error page.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ErrorsOutsideMvcTest {

    @LocalServerPort
    private int port;

    private final ObjectMapper mapper = new ObjectMapper();

    @ParameterizedTest
    @ValueSource(strings = {"/api/accounting//courses/c-1/accounts/me", "/api/accounting/courses;x=1/c-1",
        "/api/accounting/courses/%2e%2e/c-1"})
    @DisplayName("Una URL que rechaza el firewall responde 400 con ErrorApi, code y request_id")
    void aUrlRejectedByTheFirewallAnswersErrorApi(String path) throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header("X-Request-Id", "req-api-04").GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(400, response.statusCode(), response.body());
        JsonNode body = mapper.readTree(response.body());
        assertTrue(body.hasNonNull("code"), response.body());
        assertEquals("req-api-04", body.path("request_id").asText(), response.body());
        assertFalse(body.has("trace"), response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/problem+json"),
                response.headers().toString());
    }
}
