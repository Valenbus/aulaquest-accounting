package ar.edu.utn.frc.tup.p4.controllers.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.NoArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * Error mapping of the coin hold lookup, in the shared ErrorApi format. It only
 * covers that controller and takes precedence over the global handler for it.
 * A malformed identifier (400), a role denied by @PreAuthorize (403) and an
 * unexpected failure (500) are still answered by the global handler.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@NoArgsConstructor
@RestControllerAdvice(assignableTypes = CoinHoldQueryController.class)
public final class CoinHoldQueryExceptionHandler {

    /**
     * No hold has that identifier.
     * @param exception the miss raised by the use case
     * @param request the current request
     * @return 404 in the shared error format
     */
    @ExceptionHandler(HoldNotFoundException.class)
    public ResponseEntity<ErrorApi> handleHoldNotFound(HoldNotFoundException exception,
                                                       HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.HOLD_NOT_FOUND.status())
                .body(ErrorApi.of(ApiErrorCode.HOLD_NOT_FOUND, exception.getMessage(),
                        request.getRequestURI(), Map.of()));
    }
}
