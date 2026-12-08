package ar.edu.utn.frc.tup.p4.controllers.inventory;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InvalidInventoryQueryException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InventoryAccessDeniedException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.NoArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.List;
import java.util.Map;

/**
 * Error mapping of the inventory routes, in the shared ErrorApi format. It only
 * covers the two inventory controllers and takes precedence over the global
 * handler for them. A missing account (404), an inactive account (409), an
 * unexpected failure (500), an invalid body (400) and a role denied by
 * {@code @PreAuthorize} (403) are still answered by the global handler.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@NoArgsConstructor
@RestControllerAdvice(assignableTypes = {InventoryQueryController.class,
    InventoryEquipmentController.class})
public final class InventoryExceptionHandler {

    /**
     * The caller may not read that account. The body says nothing about
     * whether the account or its items exist.
     * @param exception the denial raised by the use case
     * @param request the current request
     * @return 403 in the shared error format
     */
    @ExceptionHandler(InventoryAccessDeniedException.class)
    public ResponseEntity<ErrorApi> handleAccessDenied(InventoryAccessDeniedException exception,
                                                       HttpServletRequest request) {
        return error(ApiErrorCode.ACCESS_FORBIDDEN, exception.getMessage(), request, Map.of());
    }

    /**
     * The query has an invalid page, size or identifier.
     * @param exception the validation failure raised by the use case
     * @param request the current request
     * @return 400 in the shared error format
     */
    @ExceptionHandler(InvalidInventoryQueryException.class)
    public ResponseEntity<ErrorApi> handleInvalidQuery(InvalidInventoryQueryException exception,
                                                       HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.INVALID_QUERY.status())
                .body(ErrorApi.of(ApiErrorCode.INVALID_QUERY, exception.getMessage(), request.getRequestURI(),
                        Map.of(), Map.of(), exception.getFieldErrors()));
    }

    /**
     * A query parameter that is not a number, such as {@code size=abc}. The
     * value the client sent is not echoed back.
     * @param exception the conversion failure
     * @param request the current request
     * @return 400 naming the parameter, in the shared error format
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorApi> handleTypeMismatch(MethodArgumentTypeMismatchException exception,
                                                       HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.INVALID_QUERY.status())
                .body(ErrorApi.of(ApiErrorCode.INVALID_QUERY, "Invalid query parameter", request.getRequestURI(),
                        Map.of(exception.getName(), "Invalid value"), Map.of(),
                        List.of(FieldErrorDetail.of(exception.getName(), FieldErrorCode.VALIDATION_INVALID_FORMAT))));
    }

    private static ResponseEntity<ErrorApi> error(ApiErrorCode code, String message,
                                                  HttpServletRequest request, Map<String, String> details) {
        return ResponseEntity.status(code.status())
                .body(ErrorApi.of(code, message, request.getRequestURI(), details));
    }
}
