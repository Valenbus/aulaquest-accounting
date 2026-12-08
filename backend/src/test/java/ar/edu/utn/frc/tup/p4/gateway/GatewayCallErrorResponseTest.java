package ar.edu.utn.frc.tup.p4.gateway;

import ar.edu.utn.frc.tup.p4.dtos.AccountingErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import ar.edu.utn.frc.tup.p4.exceptions.GlobalExceptionHandler;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the client of Accounting sees when a call to another service fails:
 * a stable code the front can translate and a clear message without paths,
 * scopes nor configuration.
 */
class GatewayCallErrorResponseTest {

    private static final String PATH = "/api/accounting/courses/c-1/accounts/me";

    private static final String INTERNAL_CALL = "GET /api/course/course-cohorts/{id}/membership";

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    private ResponseEntity<ErrorApi> answerFor(Reason reason) {
        GatewayCallException failure = new GatewayCallException(
                new Details(reason, "Courses", INTERNAL_CALL, null,
                        "check APP_CLIENT_SECRET and scope 'course.enrollment.read'"), null);
        return handler.handleGatewayCall(failure, new MockHttpServletRequest("GET", PATH));
    }

    @ParameterizedTest
    @EnumSource(value = Reason.class, names = {"UNAVAILABLE", "CLIENT_NOT_CONFIGURED", "TOKEN_REJECTED",
        "UNAUTHORIZED"})
    @DisplayName("Fallas transitorias o de credenciales: 503 DEPENDENCY_UNAVAILABLE, nombrando el servicio")
    void transientFailuresAreServiceUnavailable(Reason reason) {
        ResponseEntity<ErrorApi> answer = answerFor(reason);

        ErrorApi body = answer.getBody();
        assertNotNull(body);
        assertEquals(503, answer.getStatusCode().value());
        assertEquals("DEPENDENCY_UNAVAILABLE", body.error(), "codigo estable para el front");
        assertEquals(AccountingErrorCode.SERVICE_UNAVAILABLE, body.code(), "codigo del contrato comun");
        assertEquals("courses", body.params().get("dependency"));
        assertTrue(body.message().contains("Courses"), body.message());
        assertEquals(PATH, body.path());
    }

    @ParameterizedTest
    @EnumSource(value = Reason.class, names = {"FORBIDDEN", "NOT_FOUND", "BAD_RESPONSE"})
    @DisplayName("Respuestas inesperadas del otro servicio: 502 DEPENDENCY_ERROR")
    void unexpectedAnswersAreBadGateway(Reason reason) {
        ResponseEntity<ErrorApi> answer = answerFor(reason);

        ErrorApi body = answer.getBody();
        assertNotNull(body);
        assertEquals(502, answer.getStatusCode().value());
        assertEquals("DEPENDENCY_ERROR", body.error());
        assertEquals(AccountingErrorCode.BAD_GATEWAY, body.code());
        assertEquals("courses", body.params().get("dependency"));
    }

    @Test
    @DisplayName("Sesion vencida de la persona: 401 UNAUTHENTICATED, para que vuelva a iniciar sesion")
    void expiredSessionIsUnauthenticated() {
        ResponseEntity<ErrorApi> answer = answerFor(Reason.CALLER_UNAUTHENTICATED);

        ErrorApi body = answer.getBody();
        assertNotNull(body);
        assertEquals(401, answer.getStatusCode().value());
        assertEquals("UNAUTHENTICATED", body.error());
        assertTrue(body.message().contains("Sign in again"), body.message());
    }

    @Test
    @DisplayName("Falta el token de la persona: 500 generico, porque el cliente no hizo nada mal")
    void missingPersonTokenIsAnInternalError() {
        ResponseEntity<ErrorApi> answer = answerFor(Reason.CALLER_TOKEN_MISSING);

        ErrorApi body = answer.getBody();
        assertNotNull(body);
        assertEquals(500, answer.getStatusCode().value());
        assertEquals("INTERNAL_ERROR", body.error());
        assertFalse(body.message().contains("fu_at"), "nunca el detalle interno");
    }

    @Test
    @DisplayName("El Retry-After del Gateway llega a la respuesta 503 de Accounting")
    void retryAfterReachesTheAnswer() {
        GatewayCallException failure = new GatewayCallException(
                new Details(Reason.UNAVAILABLE, "Courses", INTERNAL_CALL, 503, "busy"), "5", null);

        ResponseEntity<ErrorApi> answer = handler.handleGatewayCall(failure, new MockHttpServletRequest("GET", PATH));

        assertEquals("5", answer.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
        assertEquals(5, answer.getBody().params().get("retryAfterSeconds"), "tambien como dato para el front");
    }

    @Test
    @DisplayName("Un Retry-After que no es un numero chico sale en el header pero no en params, y sigue siendo 503")
    void anOddRetryAfterNeverTurnsTheAnswerIntoA500() {
        for (String retryAfter : List.of("99999999999", "Wed, 21 Oct 2026 07:28:00 GMT", "١٢")) {
            GatewayCallException failure = new GatewayCallException(
                    new Details(Reason.UNAVAILABLE, "Courses", INTERNAL_CALL, 503, "busy"), retryAfter, null);

            ResponseEntity<ErrorApi> answer = handler.handleGatewayCall(failure, new MockHttpServletRequest("GET", PATH));

            assertEquals(503, answer.getStatusCode().value(), retryAfter);
            assertEquals(retryAfter, answer.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
            assertFalse(answer.getBody().params().containsKey("retryAfterSeconds"), retryAfter);
        }
    }

    @Test
    @DisplayName("Si falla el token del llamado, la dependencia es identity y no el servicio de destino")
    void aTokenFailureNamesIdentityAsTheDependency() {
        GatewayCallException failure = new GatewayCallException(
                new Details(Reason.UNAVAILABLE, "Identity (token for Courses)", INTERNAL_CALL, null, "down"), null);

        ResponseEntity<ErrorApi> answer = handler.handleGatewayCall(failure, new MockHttpServletRequest("GET", PATH));

        assertEquals("identity", answer.getBody().params().get("dependency"));
    }

    @ParameterizedTest
    @EnumSource(Reason.class)
    @DisplayName("El mensaje hacia afuera nunca expone la ruta interna, el scope ni la configuracion")
    void externalMessageHidesInternals(Reason reason) {
        ErrorApi body = answerFor(reason).getBody();

        assertNotNull(body);
        assertFalse(body.message().contains("/api/course"), body.message());
        assertFalse(body.message().contains("course.enrollment.read"), body.message());
        assertFalse(body.message().contains("APP_CLIENT_SECRET"), body.message());
    }
}
