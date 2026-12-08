package ar.edu.utn.frc.tup.p4.exceptions.gateway;

import lombok.Getter;

/**
 * A call to another service through the Gateway did not work.
 * The message is for logs: it names the target, the call, the reason and a
 * hint of what to check, and never carries tokens, secrets or bodies. The
 * HTTP answer of Accounting uses only reason and target, never the message.
 */
@Getter
public class GatewayCallException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Why the call failed, so the caller can decide what to do. */
    public enum Reason {
        /** APP_CLIENT_SECRET is empty: Accounting has no service credentials. */
        CLIENT_NOT_CONFIGURED,
        /** The token endpoint refused the client, the scope or the audience. */
        TOKEN_REJECTED,
        /** Timeout, refused connection, 429, 502, 503 or 504: transient. */
        UNAVAILABLE,
        /** The Gateway rejected the service token, even after renewing it. */
        UNAUTHORIZED,
        /** Denied: a 403, or a 401 of the target that wants a person. */
        FORBIDDEN,
        /** The resource does not exist, or the route is not allowlisted. */
        NOT_FOUND,
        /** Any other status, or a body Accounting cannot read. */
        BAD_RESPONSE,
        /** A person called, but their fu_at cookie did not reach Accounting. */
        CALLER_TOKEN_MISSING,
        /** The Gateway rejected the person's session: it expired or closed. */
        CALLER_UNAUTHENTICATED
    }

    /** Why the call failed. */
    private final Reason reason;

    /** Human name of the target service, e.g. Courses. */
    private final String target;

    /** HTTP status the target answered, or null if there was no answer. */
    private final Integer status;

    /** Retry-After the Gateway sent with a transient failure, or null. */
    private final String retryAfter;

    /**
     * Builds the exception with its log message already written.
     * @param details what failed: reason, target, call, status and hint
     * @param cause original failure, kept for the stack trace
     */
    public GatewayCallException(Details details, Throwable cause) {
        this(details, null, cause);
    }

    /**
     * Builds the exception and keeps the Retry-After for the HTTP answer.
     * @param details what failed: reason, target, call, status and hint
     * @param gatewayRetryAfter Retry-After of the Gateway, or null
     * @param cause original failure, kept for the stack trace
     */
    public GatewayCallException(Details details, String gatewayRetryAfter, Throwable cause) {
        super(details.message(), cause);
        this.reason = details.reason();
        this.target = details.target();
        this.status = details.status();
        this.retryAfter = gatewayRetryAfter;
    }

    /**
     * What failed in a call, ready to become a log message.
     * @param reason why the call failed
     * @param target human name of the target service
     * @param call method and path template, e.g. GET /api/course/{id}
     * @param status HTTP status, or null if there was no answer
     * @param hint what to check, in one sentence
     */
    public record Details(Reason reason, String target, String call, Integer status, String hint) {

        /**
         * Joins the parts in one line for the log.
         * @return the message of the exception
         */
        public String message() {
            String answer = status == null ? "no answer" : "HTTP " + status;
            return call + " on " + target + " failed (" + reason + ", " + answer + "): " + hint;
        }
    }
}
