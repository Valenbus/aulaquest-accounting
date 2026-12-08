package ar.edu.utn.frc.tup.p4.gateway;

import ar.edu.utn.frc.tup.p4.authz.ServiceTokenProvider;
import ar.edu.utn.frc.tup.p4.authz.ServiceTokenUnavailableException;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.configs.TraceHeadersInterceptor;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.RenewableServiceTokenProvider;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.RestGatewayClient;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * The Gateway client against a simulated Gateway: the shared service token is asked
 * for the audience, scope and organization of the work, and every failure is turned
 * into a GatewayCallException whose message says what to check.
 */
class RestGatewayClientTest {

    private static final String GATEWAY = "http://gateway.test";
    private static final String ORGANIZATION = "11111111-1111-4111-8111-111111111111";
    private static final String OTHER_ORGANIZATION = "22222222-2222-4222-8222-222222222222";
    private static final String MEMBERSHIP = "/api/course/course-cohorts/{id}/membership";
    private static final String MEMBERSHIP_URL = GATEWAY + "/api/course/course-cohorts/c-1/membership";
    private static final String SECRET = "s3cret-value";
    private static final String MEMBER_BODY = "{\"member\": true}";

    /** Body Accounting reads from the simulated Courses. */
    record Membership(boolean member) {
    }

    /** Body Accounting sends in a POST. */
    record Ask(String name) {
    }

    /** Type no message converter can build. */
    interface Unreadable {
    }

    /** What the shared provider was asked for. */
    record TokenRequest(String audience, List<String> scopes, UUID onBehalfOf, UUID organizationId) {
    }

    /** Provider that records each request and answers a fixed token, or fails. */
    static final class RecordingTokens implements ServiceTokenProvider {
        final List<TokenRequest> requests = new ArrayList<>();
        RuntimeException failWith;

        @Override
        public String token(String audience, Collection<String> scopes, UUID onBehalfOf, UUID organizationId) {
            if (failWith != null) {
                throw failWith;
            }
            requests.add(new TokenRequest(audience, List.copyOf(scopes), onBehalfOf, organizationId));
            return "svc-token";
        }
    }

    private MockRestServiceServer server;
    private RecordingTokens tokens;
    private OrganizationContext.Scope scope;
    private RestGatewayClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder()
                .baseUrl(GATEWAY)
                .requestInterceptor(new TraceHeadersInterceptor(() -> Optional.ofNullable(MDC.get("traceparent"))));
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient restClient = builder.build();
        tokens = new RecordingTokens();
        scope = OrganizationContext.open(ORGANIZATION);
        client = new RestGatewayClient(restClient, tokens);
    }

    @AfterEach
    void clearMdc() {
        scope.close();
        MDC.clear();
    }

    private void expectMembership(String token, ResponseCreator response) {
        server.expect(requestTo(MEMBERSHIP_URL))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andRespond(response);
    }

    /** 401 the Gateway itself answers when it rejects the token. */
    private static ResponseCreator gatewayRejectsToken() {
        return withStatus(HttpStatus.UNAUTHORIZED)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body("{\"type\": \"https://tpi.utn.frc/errors/not-authenticated\", \"status\": 401}");
    }

    private Membership callMembership() {
        return client.get(ServiceTarget.COURSES, MEMBERSHIP, Membership.class, "c-1");
    }

    private GatewayCallException failingCall() {
        return assertThrows(GatewayCallException.class, this::callMembership);
    }

    @Test
    @DisplayName("Un 403 sale como FORBIDDEN y nombra el problema que manda el Gateway")
    void forbiddenNamesTheProblemType() {
        expectMembership("svc-token", withStatus(HttpStatus.FORBIDDEN)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body("{\"type\": \"https://tpi.local/problems/invalid-audience\", \"status\": 403}"));

        GatewayCallException failure = failingCall();

        assertEquals(Reason.FORBIDDEN, failure.getReason());
        assertTrue(failure.getMessage().contains("invalid-audience"), failure.getMessage());
        assertTrue(failure.getMessage().contains("course-service"), "nombra la audiencia esperada");
    }

    @Test
    @DisplayName("Un 404 del destino sale como NOT_FOUND y dice que el recurso no existe")
    void notFoundOfTheTargetSaysTheResourceIsMissing() {
        expectMembership("svc-token", withStatus(HttpStatus.NOT_FOUND));

        GatewayCallException failure = failingCall();

        assertEquals(Reason.NOT_FOUND, failure.getReason());
        assertEquals(404, failure.getStatus());
        assertTrue(failure.getMessage().contains("does not have that resource"), failure.getMessage());
    }

    @Test
    @DisplayName("Un 404 route-not-found del Gateway avisa que falta la ruta: Eureka o allowlist")
    void routeNotFoundMentionsTheAllowlist() {
        expectMembership("svc-token", withStatus(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body("{\"type\": \"https://tpi.utn.frc/errors/route-not-found\", \"status\": 404}"));

        GatewayCallException failure = failingCall();

        assertEquals(Reason.NOT_FOUND, failure.getReason());
        assertTrue(failure.getMessage().contains("allowlist"), failure.getMessage());
    }

    @Test
    @DisplayName("Un 401 propio del destino no se reintenta: orienta a revisar token, audience y scopes")
    void unauthorizedFromTheTargetIsNotRetried() {
        expectMembership("svc-token", withStatus(HttpStatus.UNAUTHORIZED)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"message\": \"Authenticated user id is invalid\"}"));

        GatewayCallException failure = failingCall();

        assertEquals(Reason.FORBIDDEN, failure.getReason(), "es permanente: no tiene sentido reintentar");
        assertTrue(failure.getMessage().contains("audience and scopes"), failure.getMessage());
        server.verify();
    }

    @Test
    @DisplayName("Un 503 sale como UNAVAILABLE e incluye el Retry-After del Gateway")
    void serviceUnavailableKeepsTheRetryAfter() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, "5");
        expectMembership("svc-token", withStatus(HttpStatus.SERVICE_UNAVAILABLE).headers(headers));

        GatewayCallException failure = failingCall();

        assertEquals(Reason.UNAVAILABLE, failure.getReason());
        assertTrue(failure.getMessage().contains("Retry-After 5"), failure.getMessage());
        assertEquals("5", failure.getRetryAfter(), "llega hasta la respuesta de Accounting");
    }

    @Test
    @DisplayName("Un timeout sale como UNAVAILABLE y dice la causa")
    void timeoutIsUnavailable() {
        expectMembership("svc-token", withException(new SocketTimeoutException("Read timed out")));

        GatewayCallException failure = failingCall();

        assertEquals(Reason.UNAVAILABLE, failure.getReason());
        assertEquals(null, failure.getStatus(), "no hubo respuesta");
        assertTrue(failure.getMessage().contains("SocketTimeoutException"), failure.getMessage());
    }

    @Test
    @DisplayName("Una respuesta sin cuerpo sale como BAD_RESPONSE")
    void emptyBodyIsBadResponse() {
        expectMembership("svc-token", withSuccess());

        GatewayCallException failure = failingCall();

        assertEquals(Reason.BAD_RESPONSE, failure.getReason());
    }

    @Test
    @DisplayName("Una respuesta que no se puede leer en el tipo pedido sale como BAD_RESPONSE")
    void answerThatCannotBeReadAsTheRequestedTypeIsBadResponse() {
        expectMembership("svc-token", withSuccess(MEMBER_BODY, MediaType.APPLICATION_JSON));

        GatewayCallException failure = assertThrows(GatewayCallException.class,
                () -> client.get(ServiceTarget.COURSES, MEMBERSHIP, Unreadable.class, "c-1"));

        assertEquals(Reason.BAD_RESPONSE, failure.getReason());
        assertTrue(failure.getMessage().contains("Unreadable"), failure.getMessage());
    }

    @Test
    @DisplayName("Propaga traceparent y X-Request-Id del trabajo actual a cada llamada")
    void propagatesTheTraceToEveryCall() {
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        MDC.put("traceparent", traceparent);
        MDC.put("requestId", "req-1");
        server.expect(requestTo(MEMBERSHIP_URL))
                .andExpect(header("traceparent", traceparent))
                .andExpect(header("X-Request-Id", "req-1"))
                .andRespond(withSuccess(MEMBER_BODY, MediaType.APPLICATION_JSON));

        callMembership();

        server.verify();
    }

    @Test
    @DisplayName("Pide el token con la audiencia, el scope y la organizacion del trabajo, y lo manda como Bearer")
    void asksForTheTokenOfTheTargetAndTheOrganizationAndSendsItAsBearer() {
        expectMembership("svc-token", withSuccess(MEMBER_BODY, MediaType.APPLICATION_JSON));

        Membership answer = callMembership();

        assertTrue(answer.member(), "el cuerpo se lee en el tipo pedido");
        assertEquals(1, tokens.requests.size());
        TokenRequest request = tokens.requests.get(0);
        assertEquals("course-service", request.audience());
        assertEquals(List.of("course.enrollment.read"), request.scopes());
        assertEquals(UUID.fromString(ORGANIZATION), request.organizationId());
        assertEquals(null, request.onBehalfOf(), "a service call is never delegated");
        server.verify();
    }

    private static final String SEARCH_URL = GATEWAY + "/api/course/searches";

    private void expectSearch(String token, ResponseCreator response) {
        server.expect(requestTo(SEARCH_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE))
                .andExpect(jsonPath("$.name").value("x"))
                .andRespond(response);
    }

    private Membership callSearch() {
        return client.post(ServiceTarget.COURSES, "/api/course/searches", new Ask("x"), Membership.class);
    }

    @Test
    @DisplayName("post manda el cuerpo como JSON con el token de servicio y lee la respuesta")
    void postSendsTheJsonBodyWithTheServiceToken() {
        expectSearch("svc-token", withSuccess(MEMBER_BODY, MediaType.APPLICATION_JSON));

        assertTrue(callSearch().member());
        server.verify();
    }

    @Test
    @DisplayName("Dos organizaciones piden dos tokens: el de una nunca se usa para la otra")
    void eachOrganizationAsksForItsOwnToken() {
        expectMembership("svc-token", withSuccess(MEMBER_BODY, MediaType.APPLICATION_JSON));
        expectMembership("svc-token", withSuccess(MEMBER_BODY, MediaType.APPLICATION_JSON));

        callMembership();
        try (OrganizationContext.Scope other = OrganizationContext.open(OTHER_ORGANIZATION)) {
            callMembership();
        }

        assertEquals(List.of(UUID.fromString(ORGANIZATION), UUID.fromString(OTHER_ORGANIZATION)),
                tokens.requests.stream().map(TokenRequest::organizationId).toList());
        server.verify();
    }

    @Test
    @DisplayName("post propaga traceparent y X-Request-Id como get")
    void postPropagatesTheTrace() {
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        MDC.put("traceparent", traceparent);
        MDC.put("requestId", "req-2");
        server.expect(requestTo(SEARCH_URL))
                .andExpect(header("traceparent", traceparent))
                .andExpect(header("X-Request-Id", "req-2"))
                .andRespond(withSuccess(MEMBER_BODY, MediaType.APPLICATION_JSON));

        callSearch();

        server.verify();
    }

    @Test
    @DisplayName("Sin organizacion en el trabajo la llamada falla cerrada, sin pedir token ni llamar a nadie")
    void withoutOrganizationTheCallFailsClosed() {
        scope.close();
        try (OrganizationContext.Scope none = OrganizationContext.withoutOrganization()) {
            GatewayCallException failure = failingCall();

            assertEquals(Reason.CLIENT_NOT_CONFIGURED, failure.getReason());
            assertTrue(failure.getMessage().contains("no organization"), failure.getMessage());
        }
        assertTrue(tokens.requests.isEmpty(), "no token is requested for no organization");
        server.verify();
    }

    @Test
    @DisplayName("post: un 403 es FORBIDDEN y un 5xx es UNAVAILABLE, con el verbo en el mensaje")
    void postFailuresBecomeGatewayCallExceptions() {
        expectSearch("svc-token", withStatus(HttpStatus.FORBIDDEN)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body("{\"type\": \"https://tpi.utn.frc/errors/forbidden\", \"status\": 403}"));
        GatewayCallException denied = assertThrows(GatewayCallException.class, this::callSearch);
        assertEquals(Reason.FORBIDDEN, denied.getReason());
        assertTrue(denied.getMessage().contains("POST /api/course/searches"), denied.getMessage());

        // The mock server takes no new expectation once a request was made.
        server.reset();
        expectSearch("svc-token", withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        GatewayCallException down = assertThrows(GatewayCallException.class, this::callSearch);
        assertEquals(Reason.UNAVAILABLE, down.getReason());
        server.verify();
    }

    @Test
    @DisplayName("Si el emisor no entrega token sale UNAVAILABLE, sin el secreto en el mensaje")
    void aTokenThatCannotBeIssuedIsUnavailable() {
        tokens.failWith = new ServiceTokenUnavailableException();

        GatewayCallException failure = failingCall();

        assertEquals(Reason.UNAVAILABLE, failure.getReason());
        assertTrue(failure.getMessage().contains("course.enrollment.read"), failure.getMessage());
        assertFalse(failure.getMessage().contains(SECRET), "nunca el secreto");
        server.verify();
    }

    @Test
    @DisplayName("Con un proveedor que no se renueva, un 401 del Gateway sale UNAUTHORIZED sin reintento")
    void aGatewayRejectionWithoutRenewalIsNotRetried() {
        expectMembership("svc-token", gatewayRejectsToken());

        GatewayCallException failure = failingCall();

        assertEquals(Reason.UNAUTHORIZED, failure.getReason());
        assertEquals(1, tokens.requests.size());
        assertFalse(failure.getMessage().contains("svc-token"), "nunca el token");
        server.verify();
    }

    /** Renewable provider whose every generation hands out its own token. */
    private RestGatewayClient renewingClient(int[] generations) {
        RestClient.Builder builder = RestClient.builder().baseUrl(GATEWAY);
        server = MockRestServiceServer.bindTo(builder).build();
        RenewableServiceTokenProvider renewable = new RenewableServiceTokenProvider(() -> {
            String token = "svc-token-" + generations[0]++;
            return (audience, scopes, onBehalfOf, organizationId) -> token;
        });
        return new RestGatewayClient(builder.build(), renewable);
    }

    @Test
    @DisplayName("Un 401 del Gateway sobre el token de servicio renueva el token y reintenta una vez")
    void aGatewayRejectionRenewsTheTokenAndRetriesOnce() {
        int[] generations = {0};
        client = renewingClient(generations);
        expectMembership("svc-token-0", gatewayRejectsToken());
        expectMembership("svc-token-1", withSuccess(MEMBER_BODY, MediaType.APPLICATION_JSON));

        assertTrue(callMembership().member());
        assertEquals(2, generations[0], "el caché se descartó una sola vez");
        server.verify();
    }

    @Test
    @DisplayName("Si el token renovado también se rechaza, sale UNAUTHORIZED sin un tercer intento")
    void aSecondRejectionIsNotRetriedAgain() {
        int[] generations = {0};
        client = renewingClient(generations);
        expectMembership("svc-token-0", gatewayRejectsToken());
        expectMembership("svc-token-1", gatewayRejectsToken());

        GatewayCallException failure = failingCall();

        assertEquals(Reason.UNAUTHORIZED, failure.getReason());
        assertTrue(failure.getMessage().contains("renewed once"), failure.getMessage());
        assertEquals(2, generations[0]);
        server.verify();
    }

    @Test
    @DisplayName("Un 401 propio del destino no renueva el token aunque el proveedor pueda")
    void aRejectionByTheTargetDoesNotRenew() {
        int[] generations = {0};
        client = renewingClient(generations);
        expectMembership("svc-token-0", withStatus(HttpStatus.UNAUTHORIZED)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"message\": \"Authenticated user id is invalid\"}"));

        GatewayCallException failure = failingCall();

        assertEquals(Reason.FORBIDDEN, failure.getReason());
        assertEquals(1, generations[0]);
        server.verify();
    }
}
