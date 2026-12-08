package ar.edu.utn.frc.tup.p4.gateway;

import ar.edu.utn.frc.tup.p4.configs.TraceHeadersInterceptor;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.RestGatewayClient;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import jakarta.servlet.http.Cookie;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * getForCurrentCaller picks the identity from who called Accounting: the
 * person's own token when a person did (never Accounting's), the service
 * token when a service did or when there is no request at all.
 */
class CallerModeGatewayClientTest {

    private static final String GATEWAY = "http://gateway.test";
    private static final String MEMBERSHIP = "/api/course/course-cohorts/{id}/membership";
    private static final String MEMBERSHIP_URL = GATEWAY + "/api/course/course-cohorts/c-1/membership";
    private static final String PERSON_TOKEN = "person-token-value";
    private static final String MEMBER_BODY = "{\"member\": true}";

    /** Body Accounting reads from the simulated Courses. */
    record Membership(boolean member) {
    }

    private MockRestServiceServer server;
    private RestGatewayClient client;
    private OrganizationContext.Scope scope;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder()
                .baseUrl(GATEWAY)
                .requestInterceptor(new TraceHeadersInterceptor(Optional::empty));
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient restClient = builder.build();
        client = new RestGatewayClient(restClient, (audience, scopes, onBehalfOf, organizationId) -> "service-token");
        scope = OrganizationContext.open("11111111-1111-4111-8111-111111111111");
    }

    @AfterEach
    void clearRequest() {
        scope.close();
        RequestContextHolder.resetRequestAttributes();
    }

    private static void callerIs(String principalType, Cookie... cookies) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/accounting/courses/c-1/accounts/me");
        request.addHeader("X-Principal-Type", principalType);
        if (cookies.length > 0) {
            request.setCookies(cookies);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private Membership callMembership() {
        return client.getForCurrentCaller(ServiceTarget.COURSES, MEMBERSHIP, Membership.class, "c-1");
    }


    @Test
    @DisplayName("Si llama una persona, reenvia su cookie fu_at tal cual y no manda el token de servicio")
    void personCallForwardsTheCookieAndNeverTheServiceToken() {
        callerIs("user", new Cookie("fu_at", PERSON_TOKEN));
        server.expect(requestTo(MEMBERSHIP_URL))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.COOKIE, "fu_at=" + PERSON_TOKEN))
                .andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
                .andRespond(withSuccess(MEMBER_BODY, MediaType.APPLICATION_JSON));

        Membership answer = callMembership();

        assertTrue(answer.member());
        server.verify();
    }

    @Test
    @DisplayName("Si llama un servicio, usa el token de servicio de Accounting")
    void serviceCallUsesTheServiceToken() {
        callerIs("service");
        server.expect(requestTo(MEMBERSHIP_URL))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer service-token"))
                .andRespond(withSuccess(MEMBER_BODY, MediaType.APPLICATION_JSON));

        callMembership();

        server.verify();
    }

    @Test
    @DisplayName("Sin pedido en curso (job o consumer) usa el token de servicio")
    void noRequestUsesTheServiceToken() {
        server.expect(requestTo(MEMBERSHIP_URL))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer service-token"))
                .andRespond(withSuccess(MEMBER_BODY, MediaType.APPLICATION_JSON));

        callMembership();

        server.verify();
    }

    @Test
    @DisplayName("Una persona sin cookie falla con CALLER_TOKEN_MISSING, sin llamar a nadie ni caer al token de servicio")
    void personWithoutCookieNeverFallsBackToTheServiceToken() {
        callerIs("user");

        GatewayCallException failure = assertThrows(GatewayCallException.class, this::callMembership);

        assertEquals(Reason.CALLER_TOKEN_MISSING, failure.getReason());
        assertTrue(failure.getMessage().contains("fu_at"), failure.getMessage());
        assertTrue(failure.getMessage().contains("never falls back"), failure.getMessage());
        server.verify();
    }

    @Test
    @DisplayName("Una sesion vencida sale como CALLER_UNAUTHENTICATED, sin reintentar ni pedir tokens")
    void expiredSessionIsNotRetried() {
        callerIs("user", new Cookie("fu_at", PERSON_TOKEN));
        server.expect(requestTo(MEMBERSHIP_URL))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"type\": \"https://tpi.utn.frc/errors/session-closed\", \"status\": 401}"));

        GatewayCallException failure = assertThrows(GatewayCallException.class, this::callMembership);

        assertEquals(Reason.CALLER_UNAUTHENTICATED, failure.getReason());
        assertTrue(failure.getMessage().contains("session-closed"), failure.getMessage());
        assertFalse(failure.getMessage().contains(PERSON_TOKEN), "nunca el token de la persona");
        server.verify();
    }

    @Test
    @DisplayName("Un 403 en nombre de la persona dice que esa persona no tiene acceso")
    void forbiddenNamesThePerson() {
        callerIs("user", new Cookie("fu_at", PERSON_TOKEN));
        server.expect(requestTo(MEMBERSHIP_URL)).andRespond(withStatus(HttpStatus.FORBIDDEN));

        GatewayCallException failure = assertThrows(GatewayCallException.class, this::callMembership);

        assertEquals(Reason.FORBIDDEN, failure.getReason());
        assertTrue(failure.getMessage().contains("this person"), failure.getMessage());
        assertFalse(failure.getMessage().contains(PERSON_TOKEN), "nunca el token de la persona");
    }
}
