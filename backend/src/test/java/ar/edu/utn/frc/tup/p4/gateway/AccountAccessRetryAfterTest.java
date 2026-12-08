package ar.edu.utn.frc.tup.p4.gateway;

import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import ar.edu.utn.frc.tup.p4.exceptions.GlobalExceptionHandler;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The 503 of an account read whose permission check could not reach Courses tells the caller
 * when to retry (#509, API-01), like a direct failure of the Gateway already did.
 */
class AccountAccessRetryAfterTest {

    private static final String PATH = "/api/accounting/courses/c-1/accounts/me";
    private static final String CALL = "GET /api/course/course-cohorts/{id}/membership";

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    @DisplayName("an open circuit to Courses answers 503 with its Retry-After and the dependency")
    void carriesTheRetryAfterOfTheGatewayFailure() {
        GatewayCallException refused = new GatewayCallException(
                new Details(Reason.UNAVAILABLE, "Courses", CALL, null, "circuit open"), "15", null);

        ResponseEntity<ErrorApi> answer = handler.handleAccountAccessDenied(new AccountAccessDeniedException(
                AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE, refused), request());

        assertEquals(503, answer.getStatusCode().value());
        assertEquals("15", answer.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
        assertEquals("DEPENDENCY_UNAVAILABLE", answer.getBody().error());
        assertEquals(15, answer.getBody().params().get("retryAfterSeconds"));
        assertEquals("courses", answer.getBody().params().get("dependency"));
    }

    @Test
    @DisplayName("without a Gateway failure behind it the answer stays as it was")
    void withoutAGatewayFailureNothingChanges() {
        ResponseEntity<ErrorApi> answer = handler.handleAccountAccessDenied(new AccountAccessDeniedException(
                AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE), request());

        assertEquals(503, answer.getStatusCode().value());
        assertNull(answer.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
        assertEquals(Map.of(), answer.getBody().params());
    }

    @Test
    @DisplayName("a denial never carries a Retry-After, even with a Gateway failure behind it")
    void aDenialHasNoRetryAfter() {
        GatewayCallException failure = new GatewayCallException(
                new Details(Reason.UNAVAILABLE, "Courses", CALL, null, "busy"), "15", null);

        ResponseEntity<ErrorApi> answer = handler.handleAccountAccessDenied(new AccountAccessDeniedException(
                AccountAccessDeniedException.Reason.FORBIDDEN, failure), request());

        assertEquals(403, answer.getStatusCode().value());
        assertNull(answer.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
    }

    private static MockHttpServletRequest request() {
        return new MockHttpServletRequest("GET", PATH);
    }
}
