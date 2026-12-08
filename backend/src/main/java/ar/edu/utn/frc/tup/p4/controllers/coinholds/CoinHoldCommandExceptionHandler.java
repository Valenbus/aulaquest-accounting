package ar.edu.utn.frc.tup.p4.controllers.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldSyncRejectionException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.NoArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * Business rejections of the synchronous coin-hold endpoints, mapped to ErrorApi with the
 * code of each rejection. Validation and unreadable bodies go to GlobalExceptionHandler,
 * which returns the per-field errors of the common error contract.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@SuppressWarnings("PMD.CommentSize") // documents the HTTP contract
@NoArgsConstructor
@RestControllerAdvice(assignableTypes = CoinHoldCommandController.class)
public final class CoinHoldCommandExceptionHandler {

    /**
     * Handles business rejections from the synchronous hold facade.
     *
     * @param exception domain rejection with its ApiErrorCode
     * @param request current HTTP request
     * @return ErrorApi response with the status code and reason from the contract
     */
    @ExceptionHandler(HoldSyncRejectionException.class)
    public ResponseEntity<ErrorApi> handleHoldSyncRejection(
            HoldSyncRejectionException exception,
            HttpServletRequest request) {
        ApiErrorCode code = exception.getErrorCode();
        return ResponseEntity.status(code.status())
                .body(ErrorApi.of(code, exception.getMessage(), request.getRequestURI(), Map.of()));
    }
}
