package ar.edu.utn.frc.tup.p4.services.impl.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClientResponseException;

/** Unit tests for the gateway failure classification helpers. */
class GatewayFailuresTest {

    private static RestClientResponseException response(int status, String body, HttpHeaders headers) {
        return new RestClientResponseException("boom", status, "status", headers,
                body.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 502, 503, 504})
    void transientStatusesAreRecognised(int status) {
        assertThat(GatewayFailures.isTransient(status)).isTrue();
        assertThat(GatewayFailures.reasonFor(status)).isEqualTo(Reason.UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 400, 401, 500, 501})
    void otherStatusesAreNotTransientAndMapToBadResponse(int status) {
        assertThat(GatewayFailures.isTransient(status)).isFalse();
        assertThat(GatewayFailures.reasonFor(status)).isEqualTo(Reason.BAD_RESPONSE);
    }

    @Test
    void forbiddenAndNotFoundHaveDedicatedReasons() {
        assertThat(GatewayFailures.reasonFor(403)).isEqualTo(Reason.FORBIDDEN);
        assertThat(GatewayFailures.reasonFor(404)).isEqualTo(Reason.NOT_FOUND);
    }

    @Test
    void problemTypeReturnsLastPathSegmentOfTheProblemType() {
        RestClientResponseException ex = response(401,
                "{\"type\" : \"https://gw.example/problems/not-authenticated\",\"status\":401}", null);

        assertThat(GatewayFailures.problemType(ex)).isEqualTo("not-authenticated");
        assertThat(GatewayFailures.isTokenRejectedByGateway(ex)).isTrue();
        assertThat(GatewayFailures.isRouteMissing(ex)).isFalse();
    }

    @Test
    void routeMissingIsDetectedFromProblemType() {
        RestClientResponseException ex = response(404, "{\"type\":\"urn:x/route-not-found\"}", null);

        assertThat(GatewayFailures.isRouteMissing(ex)).isTrue();
        assertThat(GatewayFailures.isTokenRejectedByGateway(ex)).isFalse();
    }

    @Test
    void problemTypeFallsBackWhenBodyHasNoTypeField() {
        RestClientResponseException ex = response(500, "plain text, not json", null);

        assertThat(GatewayFailures.problemType(ex)).isEqualTo("no problem type");
        assertThat(GatewayFailures.isTokenRejectedByGateway(ex)).isFalse();
    }

    @Test
    void retryAfterIsReadFromHeadersAndNullWhenAbsent() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("Retry-After", "30");

        assertThat(GatewayFailures.retryAfter(response(503, "", headers))).isEqualTo("30");
        assertThat(GatewayFailures.retryAfter(response(503, "", new HttpHeaders()))).isNull();
        assertThat(GatewayFailures.retryAfter(response(503, "", null))).isNull();
    }

    @Test
    void transientDetailMentionsRetryAfterOnlyWhenPresent() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("Retry-After", "5");

        assertThat(GatewayFailures.transientDetail(response(503, "", headers)))
                .isEqualTo("not answering, Retry-After 5");
        assertThat(GatewayFailures.transientDetail(response(503, "", null))).isEqualTo("not answering");
    }

    @Test
    void rootCauseNameUnwrapsNestedExceptions() {
        Throwable nested = new RuntimeException("outer",
                new IllegalStateException("mid", new ConnectException("refused")));

        assertThat(GatewayFailures.rootCauseName(nested)).isEqualTo("ConnectException");
    }

    @Test
    void answeredFailureCarriesRetryAfterAndDetails() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("Retry-After", "12");
        RestClientResponseException cause = response(503, "", headers);
        Details details = new Details(Reason.UNAVAILABLE, "users", "GET /x", 503, "retry later");

        GatewayCallException ex = GatewayFailures.answeredFailure(details, cause);

        assertThat(ex.getRetryAfter()).isEqualTo("12");
        assertThat(ex.getReason()).isEqualTo(Reason.UNAVAILABLE);
        assertThat(ex.getStatus()).isEqualTo(503);
        assertThat(ex.getTarget()).isEqualTo("users");
        assertThat(ex.getCause()).isSameAs(cause);
        assertThat(ex.getMessage()).isEqualTo("GET /x on users failed (UNAVAILABLE, HTTP 503): retry later");
    }

    @Test
    void failureWithoutAnswerReportsNoAnswerAndNoRetryAfter() {
        Details details = new Details(Reason.UNAVAILABLE, "users", "GET /x", null, "timeout");

        GatewayCallException ex = GatewayFailures.failure(details, new RuntimeException("t"));

        assertThat(ex.getRetryAfter()).isNull();
        assertThat(ex.getStatus()).isNull();
        assertThat(ex.getMessage()).contains("no answer");
    }

    @Test
    void utilityClassCannotBeInstantiated() throws Exception {
        var ctor = GatewayFailures.class.getDeclaredConstructor();
        ctor.setAccessible(true);

        assertThatThrownBy(ctor::newInstance).hasCauseInstanceOf(UnsupportedOperationException.class);
    }
}
