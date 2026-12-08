package ar.edu.utn.frc.tup.p4.exceptions;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.BlankIdentifierException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.HistoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InventoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.sql.SQLTransientConnectionException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@RestControllerAdvice
@NoArgsConstructor
@Slf4j
// One handler per exception that reaches HTTP is the purpose of this class.
@SuppressWarnings("PMD.GodClass")
public final class GlobalExceptionHandler {

    /** Fixed message of a 500: never the text of the exception. */
    private static final String INTERNAL_ERROR_MESSAGE = "Accounting could not complete the request.";
    /** A lock wait lasts seconds: a short Retry-After is enough. */
    private static final String LOCK_CONTENTION_RETRY_AFTER_SECONDS = "1";
    /** A saturated pool lasts longer than a lock: retrying at once would feed it. */
    private static final String SERVICE_BUSY_RETRY_AFTER_SECONDS = "2";
    /** Standard params of the shared error contract (tpi-accounting#247), in camelCase. */
    private static final String RETRY_AFTER_SECONDS = "retryAfterSeconds";
    /** Short name of the service that failed. */
    private static final String DEPENDENCY = "dependency";
    /** What the route accepts: methods or media types. */
    private static final String ALLOWED = "allowed";
    /** Retry-After as seconds: ASCII digits, at most 9, so it always fits an int. */
    private static final Pattern RETRY_AFTER_DIGITS = Pattern.compile("[0-9]{1,9}");

    /** Maps the canonical missing-account error to the shared HTTP error format. */
    @ExceptionHandler(AccountNotFoundException.class)
    public ResponseEntity<ErrorApi> handleAccountNotFound(
            AccountNotFoundException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.ACCOUNT_NOT_FOUND.status())
                .body(buildError(
                        ApiErrorCode.ACCOUNT_NOT_FOUND,
                        exception.getMessage(),
                        request.getRequestURI(),
                        Map.of()));
    }

    /** Maps a missing life hold to the shared HTTP error format. */
    @ExceptionHandler(LifeHoldNotFoundException.class)
    public ResponseEntity<ErrorApi> handleLifeHoldNotFound(
            LifeHoldNotFoundException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.LIFE_HOLD_NOT_FOUND.status())
                .body(buildError(
                        ApiErrorCode.LIFE_HOLD_NOT_FOUND,
                        exception.getMessage(),
                        request.getRequestURI(),
                        Map.of()));
    }

    /**
     * Maps authentication, authorization and dependency failures
     * without exposing account data.
     */
    @ExceptionHandler(AccountAccessDeniedException.class)
    public ResponseEntity<ErrorApi> handleAccountAccessDenied(
            AccountAccessDeniedException exception,
            HttpServletRequest request) {
        return switch (exception.getReason()) {
            case UNAUTHENTICATED -> accountAccessError(ApiErrorCode.UNAUTHENTICATED, exception, request);
            case FORBIDDEN -> accountAccessError(ApiErrorCode.ACCESS_FORBIDDEN, exception, request);
            case DEPENDENCY_UNAVAILABLE -> accountAccessError(ApiErrorCode.DEPENDENCY_UNAVAILABLE, exception, request);
            case POLICY_UNAVAILABLE -> accountAccessError(ApiErrorCode.POLICY_UNAVAILABLE, exception, request);
            default -> throw new IllegalStateException("Unsupported account access reason");
        };
    }

    /** Stored PAR-12 row is unusable; the default never masks it. */
    @ExceptionHandler(LifeParametersUnavailableException.class)
    public ResponseEntity<ErrorApi> handleLifeParametersUnavailable(
            LifeParametersUnavailableException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.LIFE_PARAMETERS_UNAVAILABLE.status())
                .body(buildError(
                        ApiErrorCode.LIFE_PARAMETERS_UNAVAILABLE,
                        exception.getMessage(),
                        request.getRequestURI(),
                        Map.of()));
    }

    /**
     * Another request held the same account (or one of its holds or items)
     * longer than the lock wait (innodb_lock_wait_timeout, see
     * MysqlConnectionConfig), or MySQL chose this transaction as a deadlock
     * victim. The transaction rolled back whole, so nothing was written. It is
     * transient: 503 with Retry-After lets the caller try again, instead of the
     * generic 500. Resilience plan, 6.1.
     */
    @ExceptionHandler({PessimisticLockingFailureException.class, PessimisticLockException.class,
            LockTimeoutException.class})
    public ResponseEntity<ErrorApi> handleLockContention(
            Exception exception,
            HttpServletRequest request) {
        log.warn("Lock contention handling {} {}: {}", request.getMethod(), request.getRequestURI(),
                exception.getClass().getSimpleName());
        return ResponseEntity.status(ApiErrorCode.RESOURCE_BUSY.status())
                .header(HttpHeaders.RETRY_AFTER, LOCK_CONTENTION_RETRY_AFTER_SECONDS)
                .body(ErrorApi.of(
                        ApiErrorCode.RESOURCE_BUSY,
                        "The account is busy with another operation. Try again.",
                        request.getRequestURI(),
                        Map.of(),
                        Map.of(RETRY_AFTER_SECONDS, Integer.valueOf(LOCK_CONTENTION_RETRY_AFTER_SECONDS)),
                        List.of()));
    }

    /**
     * The pool handed out no connection within connection-timeout, so nothing
     * was written: 503 with Retry-After. Hikari throws the same
     * SQLTransientConnectionException for a busy pool, MySQL down or rotated
     * credentials; the WARN keeps its pool counters and last failure class to
     * tell them apart. DataAccessResourceFailureException also covers reads
     * without a transaction. No such cause in the chain: the generic 500.
     */
    @ExceptionHandler({CannotCreateTransactionException.class, DataAccessResourceFailureException.class})
    public ResponseEntity<ErrorApi> handleConnectionUnavailable(
            Exception exception,
            HttpServletRequest request) {
        SQLTransientConnectionException poolFailure = transientConnectionCause(exception);
        if (poolFailure == null) {
            return handleUnexpectedException(exception, request);
        }
        log.warn("No database connection available handling {} {}: {} ({}; last failure: {})",
                request.getMethod(), request.getRequestURI(), exception.getClass().getSimpleName(),
                poolFailure.getMessage(), lastFailure(poolFailure));
        return ResponseEntity.status(ApiErrorCode.SERVICE_BUSY.status())
                .header(HttpHeaders.RETRY_AFTER, SERVICE_BUSY_RETRY_AFTER_SECONDS)
                .body(ErrorApi.of(
                        ApiErrorCode.SERVICE_BUSY,
                        "The service is busy. Try again.",
                        request.getRequestURI(),
                        Map.of(),
                        Map.of(RETRY_AFTER_SECONDS, Integer.valueOf(SERVICE_BUSY_RETRY_AFTER_SECONDS)),
                        List.of()));
    }

    /**
     * Maps a failed call to another service without exposing internals.
     * Expired session of the person: 401. Person token missing (a bug or a
     * request that skipped the Gateway): 500. Missing credentials and
     * transient failures: 503. An odd answer: 502.
     */
    @ExceptionHandler(GatewayCallException.class)
    public ResponseEntity<ErrorApi> handleGatewayCall(
            GatewayCallException exception,
            HttpServletRequest request) {
        if (exception.getReason() == GatewayCallException.Reason.CALLER_UNAUTHENTICATED) {
            return ResponseEntity.status(ApiErrorCode.UNAUTHENTICATED.status())
                    .body(buildError(ApiErrorCode.UNAUTHENTICATED,
                            "Your session is no longer valid. Sign in again.", request.getRequestURI(), Map.of()));
        }
        if (exception.getReason() == GatewayCallException.Reason.CALLER_TOKEN_MISSING) {
            return ResponseEntity.status(ApiErrorCode.INTERNAL_ERROR.status())
                    .body(buildError(ApiErrorCode.INTERNAL_ERROR,
                            INTERNAL_ERROR_MESSAGE, request.getRequestURI(), Map.of()));
        }
        boolean unavailable = switch (exception.getReason()) {
            case UNAVAILABLE, CLIENT_NOT_CONFIGURED, TOKEN_REJECTED, UNAUTHORIZED -> true;
            default -> false;
        };
        ApiErrorCode code = unavailable ? ApiErrorCode.DEPENDENCY_UNAVAILABLE : ApiErrorCode.DEPENDENCY_ERROR;
        String message = unavailable
                ? exception.getTarget() + " is not available right now. Try again in a few minutes."
                : "Accounting could not complete the request because " + exception.getTarget()
                        + " did not answer as expected.";
        ResponseEntity.BodyBuilder answer = ResponseEntity.status(code.status());
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(DEPENDENCY, dependencyOf(exception.getTarget()));
        if (unavailable && exception.getRetryAfter() != null) {
            answer.header(HttpHeaders.RETRY_AFTER, exception.getRetryAfter());
            Integer seconds = retryAfterSeconds(exception.getRetryAfter());
            if (seconds != null) {
                params.put(RETRY_AFTER_SECONDS, seconds);
            }
        }
        return answer.body(ErrorApi.of(code, message, request.getRequestURI(), Map.of(), params, List.of()));
    }

    /**
     * The account exists but is no longer active. Every route answers it the
     * same way; before this handler only inventory did, and the rest gave 500.
     * Challenge reservations keep their own {reason, code, message} answer.
     */
    @ExceptionHandler(AccountInactiveException.class)
    public ResponseEntity<ErrorApi> handleAccountInactive(
            AccountInactiveException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.ACCOUNT_INACTIVE.status())
                .body(buildError(ApiErrorCode.ACCOUNT_INACTIVE, exception.getMessage(), request.getRequestURI(),
                        Map.of()));
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorApi> handleBusinessException(
            BusinessException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(exception.getErrorCode().status())
                .body(ErrorApi.of(
                        exception.getErrorCode(),
                        exception.getMessage(),
                        request.getRequestURI(),
                        Map.of(),
                        Map.of(),
                        exception.getFieldErrors()));
    }

    /**
     * A request without a valid Gateway identity. The security chain hands it
     * over (see SecurityConfig), so a 401 has the same body as every other error.
     */
    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ErrorApi> handleUnauthenticated(
            AuthenticationException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.UNAUTHENTICATED.status())
                .body(buildError(ApiErrorCode.UNAUTHENTICATED,
                        "Authentication is required", request.getRequestURI(), Map.of()));
    }

    /**
     * A URL the security firewall rejected before any route (API-04): it comes
     * from SecurityConfig.requestRejectedHandler. The message never repeats why
     * the firewall rejected it.
     */
    @ExceptionHandler(RequestRejectedException.class)
    public ResponseEntity<ErrorApi> handleRequestRejected(
            RequestRejectedException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.REQUEST_REJECTED.status())
                .body(buildError(ApiErrorCode.REQUEST_REJECTED,
                        "The request URL is not allowed", request.getRequestURI(), Map.of()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorApi> handleSecurityAccessDenied(
            AccessDeniedException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.ACCESS_FORBIDDEN.status())
                .body(buildError(ApiErrorCode.ACCESS_FORBIDDEN,
                        "Access denied", request.getRequestURI(), Map.of()));
    }

    /**
     * Maps a denial decided by the use case (capa 2): the coins history, and the
     * inventory routes outside the inventory advice (the item movements).
     */
    @ExceptionHandler({HistoryAccessDeniedException.class, InventoryAccessDeniedException.class})
    public ResponseEntity<ErrorApi> handleHistoryAccessDenied(
            RuntimeException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.ACCESS_FORBIDDEN.status())
                .body(buildError(ApiErrorCode.ACCESS_FORBIDDEN,
                        "Access denied", request.getRequestURI(), Map.of()));
    }

    /** Maps an out-of-range page, size or time window of the coins history. */
    @ExceptionHandler(InvalidHistoryQueryException.class)
    public ResponseEntity<ErrorApi> handleInvalidHistoryQuery(
            InvalidHistoryQueryException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.INVALID_QUERY.status())
                .body(ErrorApi.of(
                        ApiErrorCode.INVALID_QUERY,
                        exception.getMessage(),
                        request.getRequestURI(),
                        Map.of(),
                        Map.of(),
                        exception.getFieldErrors()));
    }

    /**
     * A blank student or cohort identifier in the path or the query: the same
     * 400 as the inventory queries. Only this subtype of IllegalArgumentException
     * is mapped; any other one is still a bug and falls to the catch-all.
     */
    @ExceptionHandler(BlankIdentifierException.class)
    public ResponseEntity<ErrorApi> handleBlankIdentifier(
            BlankIdentifierException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.INVALID_QUERY.status())
                .body(ErrorApi.of(
                        ApiErrorCode.INVALID_QUERY,
                        exception.getMessage(),
                        request.getRequestURI(),
                        Map.of(),
                        Map.of(),
                        exception.getFieldErrors()));
    }

    /** Maps an unconvertible query or path parameter, e.g. a malformed date. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorApi> handleTypeMismatch(
            MethodArgumentTypeMismatchException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.INVALID_PARAMETER.status())
                .body(ErrorApi.of(
                        ApiErrorCode.INVALID_PARAMETER,
                        "Invalid value for parameter '" + exception.getName() + "'",
                        request.getRequestURI(),
                        Map.of(),
                        Map.of(),
                        List.of(FieldErrorDetail.of(exception.getName(), FieldErrorCode.VALIDATION_INVALID_FORMAT))));
    }

    /** A required query parameter is missing. Before this handler it was a 500. */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ErrorApi> handleMissingParameter(
            MissingServletRequestParameterException exception,
            HttpServletRequest request) {
        return missing(exception.getParameterName(), "Required parameter is missing", request);
    }

    /** A required header is missing. Before this handler it was a 500. */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ErrorApi> handleMissingHeader(
            MissingRequestHeaderException exception,
            HttpServletRequest request) {
        return missing(exception.getHeaderName(), "Required header is missing", request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorApi> handleValidationException(
            MethodArgumentNotValidException exception,
            HttpServletRequest request) {
        Map<String, String> validationErrors = new LinkedHashMap<>();
        for (FieldError fieldError : exception.getBindingResult().getFieldErrors()) {
            validationErrors.put(fieldError.getField(), fieldError.getDefaultMessage());
        }

        return ResponseEntity.status(ApiErrorCode.VALIDATION_ERROR.status())
                .body(ErrorApi.of(
                        ApiErrorCode.VALIDATION_ERROR,
                        "Request validation failed",
                        request.getRequestURI(),
                        validationErrors,
                        Map.of(),
                        FieldErrors.fromFieldErrors(exception.getBindingResult().getFieldErrors())));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorApi> handleConstraintViolation(
            ConstraintViolationException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.VALIDATION_ERROR.status())
                .body(ErrorApi.of(
                        ApiErrorCode.VALIDATION_ERROR,
                        exception.getMessage(),
                        request.getRequestURI(),
                        Map.of(),
                        Map.of(),
                        exception.getConstraintViolations() == null
                                ? List.of() : FieldErrors.fromViolations(exception.getConstraintViolations())));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorApi> handleNotReadableMessage(
            HttpMessageNotReadableException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.INVALID_REQUEST_BODY.status())
                .body(buildError(
                        ApiErrorCode.INVALID_REQUEST_BODY,
                        "Request body is invalid",
                        request.getRequestURI(),
                        Map.of()));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorApi> handleNoResourceFound(
            NoResourceFoundException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.RESOURCE_NOT_FOUND.status())
                .body(buildError(
                        ApiErrorCode.RESOURCE_NOT_FOUND,
                        "Resource not found",
                        request.getRequestURI(),
                        Map.of()));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorApi> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException exception,
            HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.METHOD_NOT_ALLOWED.status())
                .body(ErrorApi.of(
                        ApiErrorCode.METHOD_NOT_ALLOWED,
                        exception.getMessage(),
                        request.getRequestURI(),
                        Map.of(),
                        methodParams(exception),
                        List.of()));
    }

    /** The Content-Type of the body is not accepted. Before this handler it was a 500. */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ErrorApi> handleMediaTypeNotSupported(
            HttpMediaTypeNotSupportedException exception,
            HttpServletRequest request) {
        List<String> allowed = exception.getSupportedMediaTypes().stream().map(MediaType::toString).toList();
        return ResponseEntity.status(ApiErrorCode.UNSUPPORTED_MEDIA_TYPE.status())
                .body(ErrorApi.of(
                        ApiErrorCode.UNSUPPORTED_MEDIA_TYPE,
                        "Content type is not supported",
                        request.getRequestURI(),
                        Map.of(),
                        Map.of(ALLOWED, allowed),
                        List.of()));
    }

    /**
     * The Accept header allows no type the route produces, such as text/html on
     * a JSON route: a client error, not an unexpected one (B15 of the 2026-11-04
     * audit). The Content-Type is set here so the ErrorApi is written as
     * problem+json even if the client did not ask for it; left to the
     * negotiation it could not be written and Spring answered a 406 without body.
     */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<ErrorApi> handleMediaTypeNotAcceptable(
            HttpMediaTypeNotAcceptableException exception,
            HttpServletRequest request) {
        List<String> allowed = exception.getSupportedMediaTypes().stream().map(MediaType::toString).toList();
        return ResponseEntity.status(ApiErrorCode.NOT_ACCEPTABLE.status())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(ErrorApi.of(
                        ApiErrorCode.NOT_ACCEPTABLE,
                        "No acceptable representation",
                        request.getRequestURI(),
                        Map.of(),
                        Map.of(ALLOWED, allowed),
                        List.of()));
    }

    /**
     * An error nobody foresaw: logged with its stack trace for a person to look
     * at. The client gets a fixed message: the text of an internal exception can
     * leak paths, service names or configuration. The request_id of the body
     * finds the detail in the logs.
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorApi> handleUnexpectedException(
            Exception exception,
            HttpServletRequest request) {
        log.error("Unexpected error handling {} {}", request.getMethod(), request.getRequestURI(), exception);
        return ResponseEntity.status(ApiErrorCode.INTERNAL_ERROR.status())
                .body(buildError(
                        ApiErrorCode.INTERNAL_ERROR,
                        INTERNAL_ERROR_MESSAGE,
                        request.getRequestURI(),
                        Map.of()));
    }

    private ResponseEntity<ErrorApi> missing(String name, String message, HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.VALIDATION_ERROR.status())
                .body(ErrorApi.of(ApiErrorCode.VALIDATION_ERROR, message, request.getRequestURI(),
                        Map.of(name, "Required"), Map.of(),
                        List.of(FieldErrorDetail.of(name, FieldErrorCode.VALIDATION_REQUIRED))));
    }

    /**
     * Hikari's wait for a free connection, wrapped by Spring and by Hibernate
     * at different depths depending on who asked for the connection. Null
     * when the chain has none.
     */
    private static SQLTransientConnectionException transientConnectionCause(Throwable exception) {
        for (Throwable cause = exception.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLTransientConnectionException transientCause) {
                return transientCause;
            }
        }
        return null;
    }

    /**
     * Class of the deepest cause under Hikari's exception, which is the last
     * error opening a connection to MySQL (none when the pool was only busy).
     * Only the class: its message can carry the host or the user.
     */
    private static String lastFailure(SQLTransientConnectionException poolFailure) {
        Throwable root = poolFailure.getCause();
        if (root == null) {
            return "none";
        }
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName();
    }

    /**
     * Retry-After in seconds, when it is a plain number that fits an int. It
     * can also be an HTTP date, or anything the other service sent: then the
     * header still goes out as it came and params leaves it out. Parsing here
     * must never turn the 503 into a 500.
     */
    private static Integer retryAfterSeconds(String retryAfter) {
        if (!RETRY_AFTER_DIGITS.matcher(retryAfter).matches()) {
            return null;
        }
        return Integer.valueOf(retryAfter);
    }

    private static Map<String, Object> methodParams(HttpRequestMethodNotSupportedException exception) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("method", exception.getMethod());
        if (exception.getSupportedMethods() != null) {
            params.put(ALLOWED, List.of(exception.getSupportedMethods()));
        }
        return params;
    }

    /**
     * Short name of a dependency for params.dependency, from the name the
     * gateway client gives it: "Courses" is courses, and the token of a call,
     * "Identity (token for Courses)", is identity.
     */
    private static String dependencyOf(String target) {
        if (target == null || target.isBlank()) {
            return "unknown";
        }
        return target.strip().split("[\\s(]", 2)[0].toLowerCase(Locale.ROOT);
    }

    private ErrorApi buildError(
            ApiErrorCode code,
            String message,
            String path,
            Map<String, String> validationErrors) {
        return ErrorApi.of(code, message, path, validationErrors);
    }

    private ResponseEntity<ErrorApi> accountAccessError(
            ApiErrorCode code,
            AccountAccessDeniedException exception,
            HttpServletRequest request) {
        GatewayCallException gatewayFailure = code == ApiErrorCode.DEPENDENCY_UNAVAILABLE
                && exception.getCause() instanceof GatewayCallException failure ? failure : null;
        if (gatewayFailure == null) {
            return ResponseEntity.status(code.status())
                    .body(buildError(code, exception.getMessage(), request.getRequestURI(), Map.of()));
        }
        // Courses did not answer: the same dependency and Retry-After as a
        // Gateway failure, so a refused call (#509) says when to retry.
        ResponseEntity.BodyBuilder answer = ResponseEntity.status(code.status());
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(DEPENDENCY, dependencyOf(gatewayFailure.getTarget()));
        if (gatewayFailure.getRetryAfter() != null) {
            answer.header(HttpHeaders.RETRY_AFTER, gatewayFailure.getRetryAfter());
            Integer seconds = retryAfterSeconds(gatewayFailure.getRetryAfter());
            if (seconds != null) {
                params.put(RETRY_AFTER_SECONDS, seconds);
            }
        }
        return answer.body(ErrorApi.of(code, exception.getMessage(), request.getRequestURI(), Map.of(), params,
                List.of()));
    }
}

