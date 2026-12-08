package ar.edu.utn.frc.tup.p4.dtos;

import ar.edu.utn.frc.tup.p4.configs.TraceCorrelationFilter;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.MDC;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Body of every HTTP error, sent as application/problem+json
 * (ProblemJsonContentTypeAdvice). Multi-word fields travel in snake_case; the
 * keys inside validationErrors are parameter names and stay as they are,
 * and so do the keys of params, which the shared error contract
 * (tpi-accounting#247) names in camelCase for every service. The components
 * follow the order of that contract: first the RFC 9457 members and the
 * contract fields, then the legacy ones (error, message, path, request_id,
 * validation_errors), which still travel until the front stops reading them.
 * @param type RFC 9457 type: about:blank, except the organization errors, which carry the platform's absolute URI
 * @param title RFC 9457 title: the standard reason phrase of the status
 * @param status HTTP status code
 * @param detail RFC 9457 detail: the same text as message
 * @param instance RFC 9457 instance: the same request path as path
 * @param code stable code of the shared error contract, the one the front translates
 * @param params variable data of the message, or empty; never an internal detail
 * @param errors one entry per invalid field, or empty
 * @param timestamp when the error was answered
 * @param error cause the front read before code; kept until it stops reading it
 * @param message text in English, without internal detail
 * @param path request path
 * @param requestId X-Request-Id, to find the case in the logs
 * @param validationErrors invalid fields or parameters with their message, or empty; superseded by errors
 */
@SuppressWarnings({"PMD.CommentSize", "PMD.ExcessiveParameterList"}) // one component per field of the contract
public record ErrorApi(
        String type,
        String title,
        Integer status,
        String detail,
        String instance,
        AccountingErrorCode code,
        Map<String, Object> params,
        List<FieldErrorDetail> errors,
        Instant timestamp,
        String error,
        String message,
        String path,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("validation_errors") Map<String, String> validationErrors) {

    /**
     * RFC 9457 type of every error. Never a URI ending in a Gateway slug
     * (not-authenticated, service-unavailable): the front's interceptor would
     * sign out or retry on its own.
     */
    public static final String PROBLEM_TYPE = "about:blank";

    /**
     * Body for the request in course, without params nor field errors.
     * @param cause cause of the error, with its code and HTTP status
     * @param message text for the client, without internal detail
     * @param path request path
     * @param validationErrors invalid fields or parameters, or empty
     * @return the error body
     */
    @SuppressWarnings("PMD.CommentSize") // one @param per argument
    public static ErrorApi of(ApiErrorCode cause, String message, String path,
                              Map<String, String> validationErrors) {
        return of(cause, message, path, validationErrors, Map.of(), List.of());
    }

    /**
     * Body for the request in course: timestamped now, with the request id
     * that TraceCorrelationFilter left in the MDC. The status comes from the
     * cause, so a cause never travels with two different statuses; detail and
     * instance repeat message and path, so they never disagree.
     * @param cause cause of the error, with its code and HTTP status
     * @param message text for the client, without internal detail
     * @param path request path
     * @param validationErrors invalid fields or parameters, or empty
     * @param params variable data of the message, or empty
     * @param errors one entry per invalid field, or empty
     * @return the error body
     */
    @SuppressWarnings({"PMD.CommentSize", "PMD.ExcessiveParameterList"}) // one @param per argument
    public static ErrorApi of(ApiErrorCode cause, String message, String path,
                              Map<String, String> validationErrors, Map<String, Object> params,
                              List<FieldErrorDetail> errors) {
        return new ErrorApi(cause.problemType(), cause.status().getReasonPhrase(), cause.status().value(), message, path,
                cause.code(), params, errors, Instant.now(), cause.name(), message, path,
                MDC.get(TraceCorrelationFilter.MDC_REQUEST_ID), validationErrors);
    }
}
