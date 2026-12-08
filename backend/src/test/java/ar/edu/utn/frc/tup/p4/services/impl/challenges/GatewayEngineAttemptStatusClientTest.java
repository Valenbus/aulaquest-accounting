package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.authz.AuthzProperties;
import ar.edu.utn.frc.tup.p4.authz.HttpServiceTokenProvider;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatus;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.RestGatewayClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** The batch query against a simulated Gateway, through the real RestGatewayClient. */
class GatewayEngineAttemptStatusClientTest {

    private static final String GATEWAY = "http://gateway.test";
    private static final String STATUS_URL = GATEWAY + GatewayEngineAttemptStatusClient.PATH;
    private static final String TOKEN_URL = GATEWAY + "/api/users/public/auth/token";
    private static final String ORGANIZATION = "11111111-1111-4111-8111-111111111111";
    private static final String TOKEN = "e30.eyJleHAiOiA0MTAyNDQ0ODAwfQ.sig";

    private MockRestServiceServer server;
    private GatewayEngineAttemptStatusClient client;
    private OrganizationContext.Scope scope;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(GATEWAY);
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient restClient = builder.build();
        AuthzProperties.ServiceToken token = new AuthzProperties.ServiceToken();
        token.setUrl(TOKEN_URL);
        token.setClientId("accounting-service");
        token.setClientSecret("s3cret");
        RestGatewayClient gateway = new RestGatewayClient(restClient,
                new HttpServiceTokenProvider(restClient, token, Clock.systemUTC(), new SimpleMeterRegistry()));
        client = new GatewayEngineAttemptStatusClient(gateway, 100);
        scope = OrganizationContext.open(ORGANIZATION);
        server.expect(requestTo(TOKEN_URL))
                .andRespond(withSuccess("{\"access_token\": \"" + TOKEN + "\"}", MediaType.APPLICATION_JSON));
    }

    @AfterEach
    void clearOrganization() {
        scope.close();
    }

    private static String id(int number) {
        return String.format("00000000-0000-4000-8000-%012d", number);
    }

    private static List<String> ids(int count) {
        return IntStream.range(0, count).mapToObj(i -> id(i)).toList();
    }

    private static String answerFor(List<String> ids) {
        List<String> rows = new ArrayList<>();
        for (String id : ids) {
            rows.add("{\"attempt_id\": \"" + id + "\", \"found\": false}");
        }
        return "{\"attempts\": [" + String.join(",", rows) + "]}";
    }

    @Test
    @DisplayName("Manda attempt_ids en snake_case con el token de servicio y lee la fila completa")
    void sendsSnakeCaseAndReadsTheRow() {
        server.expect(requestTo(STATUS_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer " + TOKEN))
                .andExpect(jsonPath("$.attempt_ids[0]").value("00000000-0000-4000-8000-000000000001"))
                .andRespond(withSuccess("{\"attempts\": [{\"attempt_id\": \"00000000-0000-4000-8000-000000000001\", \"found\": true, "
                        + "\"status\": \"BRAND_NEW\", \"closed\": true, \"closure_reason\": null, "
                        + "\"completed_at\": \"2026-10-30T10:00:00Z\", \"closure_event_published\": true, "
                        + "\"extra\": 1}]}", MediaType.APPLICATION_JSON));

        EngineAttemptStatus row = client.statusOf(List.of("00000000-0000-4000-8000-000000000001")).get("00000000-0000-4000-8000-000000000001");

        assertEquals("BRAND_NEW", row.status(), "a status it does not know is just text");
        assertTrue(row.closed());
        assertEquals(Instant.parse("2026-10-30T10:00:00Z"), row.completedAt());
        assertTrue(row.closureEventPublished());
        assertNull(row.closureReason());
        server.verify();
    }

    @Test
    @DisplayName("230 ids salen en lotes de 100, 100 y 30")
    void splitsInBatchesOf100() {
        List<String> all = ids(230);
        for (int from = 0; from < 230; from += 100) {
            List<String> batch = all.subList(from, Math.min(from + 100, 230));
            server.expect(requestTo(STATUS_URL))
                    .andExpect(jsonPath("$.attempt_ids.length()").value(batch.size()))
                    .andExpect(jsonPath("$.attempt_ids[0]").value(batch.get(0)))
                    .andRespond(withSuccess(answerFor(batch), MediaType.APPLICATION_JSON));
        }

        Map<String, EngineAttemptStatus> result = client.statusOf(all);

        assertEquals(230, result.size());
        assertFalse(result.get(id(229)).found());
        server.verify();
    }

    @Test
    @DisplayName("Un id repetido se pregunta una sola vez")
    void repeatedIdsAreAskedOnce() {
        server.expect(requestTo(STATUS_URL))
                .andExpect(jsonPath("$.attempt_ids.length()").value(1))
                .andRespond(withSuccess(answerFor(List.of("00000000-0000-4000-8000-000000000001")), MediaType.APPLICATION_JSON));

        assertEquals(1, client.statusOf(List.of("00000000-0000-4000-8000-000000000001", "00000000-0000-4000-8000-000000000001")).size());
        server.verify();
    }

    @Test
    @DisplayName("Una fila con un id que no se pidio invalida el lote: no se devuelve ninguna")
    void anIdThatWasNotAskedInvalidatesTheBatch() {
        server.expect(requestTo(STATUS_URL))
                .andRespond(withSuccess(answerFor(List.of("00000000-0000-4000-8000-0000000000ff")), MediaType.APPLICATION_JSON));

        assertTrue(client.statusOf(List.of("00000000-0000-4000-8000-000000000001")).isEmpty());
    }

    @Test
    @DisplayName("Una respuesta con menos filas que ids invalida el lote")
    void fewerRowsThanIdsInvalidatesTheBatch() {
        server.expect(requestTo(STATUS_URL))
                .andRespond(withSuccess(answerFor(List.of("00000000-0000-4000-8000-000000000001")), MediaType.APPLICATION_JSON));

        assertTrue(client.statusOf(List.of("00000000-0000-4000-8000-000000000001", "00000000-0000-4000-8000-000000000002")).isEmpty());
    }

    @Test
    @DisplayName("Un lote invalido no impide leer los otros")
    void anInvalidBatchDoesNotHideTheOthers() {
        List<String> all = ids(101);
        server.expect(requestTo(STATUS_URL))
                .andRespond(withSuccess("{\"attempts\": []}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(STATUS_URL))
                .andRespond(withSuccess(answerFor(all.subList(100, 101)), MediaType.APPLICATION_JSON));

        Map<String, EngineAttemptStatus> result = client.statusOf(all);

        assertEquals(1, result.size());
        assertTrue(result.containsKey(id(100)));
    }

    @Test
    @DisplayName("Un lote que el motor rechaza (400) no impide leer los otros")
    void aRejectedBatchDoesNotHideTheOthers() {
        List<String> all = ids(101);
        server.expect(requestTo(STATUS_URL)).andRespond(withStatus(HttpStatus.BAD_REQUEST));
        server.expect(requestTo(STATUS_URL))
                .andRespond(withSuccess(answerFor(all.subList(100, 101)), MediaType.APPLICATION_JSON));

        Map<String, EngineAttemptStatus> result = client.statusOf(all);

        assertEquals(1, result.size());
        assertTrue(result.containsKey(id(100)));
        server.verify();
    }

    @Test
    @DisplayName("Un id que no es UUID no se pregunta: no arrastra a los otros de su lote")
    void anIdThatIsNotAUuidIsNeverAsked() {
        server.expect(requestTo(STATUS_URL))
                .andExpect(jsonPath("$.attempt_ids.length()").value(1))
                .andExpect(jsonPath("$.attempt_ids[0]").value(id(1)))
                .andRespond(withSuccess(answerFor(List.of(id(1))), MediaType.APPLICATION_JSON));

        Map<String, EngineAttemptStatus> result = client.statusOf(List.of("not-a-uuid", id(1)));

        assertEquals(List.of(id(1)), List.copyOf(result.keySet()));
        server.verify();
    }

    @Test
    @DisplayName("Si ningun id es UUID no se llama al motor")
    void withoutValidIdsTheEngineIsNotCalled() {
        assertTrue(client.statusOf(List.of("not-a-uuid", "")).isEmpty());
    }

    @Test
    @DisplayName("Un 403 sale como GatewayCallException FORBIDDEN")
    void forbiddenIsAGatewayCallException() {
        server.expect(requestTo(STATUS_URL)).andRespond(withStatus(HttpStatus.FORBIDDEN));

        GatewayCallException failure = assertThrows(GatewayCallException.class,
                () -> client.statusOf(List.of("00000000-0000-4000-8000-000000000001")));

        assertEquals(Reason.FORBIDDEN, failure.getReason());
    }

    @Test
    @DisplayName("Un 5xx sale como GatewayCallException UNAVAILABLE")
    void serverErrorIsUnavailable() {
        server.expect(requestTo(STATUS_URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        GatewayCallException failure = assertThrows(GatewayCallException.class,
                () -> client.statusOf(List.of("00000000-0000-4000-8000-000000000001")));

        assertEquals(Reason.UNAVAILABLE, failure.getReason());
    }

    @Test
    @DisplayName("El tamano de lote tiene que estar entre 1 y 100")
    void batchSizeIsValidated() {
        assertThrows(IllegalArgumentException.class, () -> new GatewayEngineAttemptStatusClient(null, 0));
        assertThrows(IllegalArgumentException.class, () -> new GatewayEngineAttemptStatusClient(null, 101));
    }
}
