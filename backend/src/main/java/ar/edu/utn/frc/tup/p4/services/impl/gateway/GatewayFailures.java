package ar.edu.utn.frc.tup.p4.services.impl.gateway;

import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClientResponseException;

/**
 * Turns the ways an HTTP call can fail into a GatewayCallException with a
 * message that says what to check. Shared by the token provider and the
 * client, so both explain failures the same way.
 */
public final class GatewayFailures {

    /** Statuses that mean "try again later": the target is busy or down. */
    private static final Set<Integer> TRANSIENT_STATUSES = Set.of(429, 502, 503, 504);

    /** The type field of a problem+json body, as the Gateway writes it. */
    private static final Pattern PROBLEM_TYPE = Pattern.compile("\"type\"\\s*:\\s*\"([^\"]+)\"");

    /** Problem type of the Gateway's own 401: it rejected the token. */
    private static final String NOT_AUTHENTICATED = "not-authenticated";

    /** Problem type of the Gateway's own 404: no route to the target. */
    private static final String ROUTE_NOT_FOUND = "route-not-found";

    /** Header with the seconds to wait before trying again. */
    private static final String RETRY_AFTER = "Retry-After";

    /** Utility class, never instantiated. */
    private GatewayFailures() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Builds the exception for a known reason.
     * @param details reason, target, call, status and hint
     * @param cause original failure, may be null
     * @return the exception, ready to throw
     */
    public static GatewayCallException failure(Details details, Throwable cause) {
        return new GatewayCallException(details, cause);
    }

    /**
     * Builds the exception and keeps the Retry-After of the answer.
     * @param details reason, target, call, status and hint
     * @param cause error answer of the call
     * @return the exception, ready to throw
     */
    public static GatewayCallException answeredFailure(Details details, RestClientResponseException cause) {
        return new GatewayCallException(details, retryAfter(cause), cause);
    }

    /**
     * Tells whether a 401 comes from the Gateway rejecting the token, and
     * not from the target, which would say so with its own body.
     * @param exception the 401 answer
     * @return true if the problem type is not-authenticated
     */
    public static boolean isTokenRejectedByGateway(RestClientResponseException exception) {
        return NOT_AUTHENTICATED.equals(problemType(exception));
    }

    /**
     * Tells whether a 404 comes from the Gateway having no route.
     * @param exception the 404 answer
     * @return true if the problem type is route-not-found
     */
    public static boolean isRouteMissing(RestClientResponseException exception) {
        return ROUTE_NOT_FOUND.equals(problemType(exception));
    }

    /**
     * Reads the Retry-After header of an answer.
     * @param exception error answer of the call
     * @return the header value, or null if absent
     */
    public static String retryAfter(RestClientResponseException exception) {
        return exception.getResponseHeaders() == null
                ? null : exception.getResponseHeaders().getFirst(RETRY_AFTER);
    }

    /**
     * Tells whether a status means the target is temporarily unavailable.
     * @param status HTTP status
     * @return true for 429, 502, 503 and 504
     */
    public static boolean isTransient(int status) {
        return TRANSIENT_STATUSES.contains(status);
    }

    /**
     * Explains a transient status, with Retry-After when the Gateway sent it.
     * @param exception error answer of the call
     * @return a short description such as "busy, Retry-After 5"
     */
    public static String transientDetail(RestClientResponseException exception) {
        String retryAfter = retryAfter(exception);
        return retryAfter == null ? "not answering" : "not answering, Retry-After " + retryAfter;
    }

    /**
     * Reads the problem type of an error body, e.g. invalid-audience.
     * @param exception error answer of the call
     * @return the last segment of the type, or "no problem type"
     */
    public static String problemType(RestClientResponseException exception) {
        Matcher matcher = PROBLEM_TYPE.matcher(exception.getResponseBodyAsString());
        if (!matcher.find()) {
            return "no problem type";
        }
        String type = matcher.group(1);
        return type.substring(type.lastIndexOf('/') + 1);
    }

    /**
     * Names the low-level cause of a call that got no answer at all.
     * @param exception failure without an HTTP answer
     * @return the simple name of the deepest cause, e.g. SocketTimeoutException
     */
    public static String rootCauseName(Throwable exception) {
        return NestedExceptionUtils.getMostSpecificCause(exception).getClass().getSimpleName();
    }

    /**
     * Reason for an answered call that is not a success nor a 401.
     * @param status HTTP status
     * @return FORBIDDEN, NOT_FOUND, UNAVAILABLE or BAD_RESPONSE
     */
    public static Reason reasonFor(int status) {
        if (status == HttpStatus.FORBIDDEN.value()) {
            return Reason.FORBIDDEN;
        }
        if (status == HttpStatus.NOT_FOUND.value()) {
            return Reason.NOT_FOUND;
        }
        return isTransient(status) ? Reason.UNAVAILABLE : Reason.BAD_RESPONSE;
    }
}
