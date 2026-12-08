package ar.edu.utn.frc.tup.p4.exceptions;

import ar.edu.utn.frc.tup.p4.configs.AnalyticReadLimiter;
import ar.edu.utn.frc.tup.p4.configs.AnalyticReadMetrics;
import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;
import java.util.Map;

// SCALE-04 (#528): los dos 503 de las lecturas de docentes y ADMIN. Usan el
// mismo codigo que el pool agotado (SERVICE_BUSY, decision del 2026-11-22): el
// front ya lo traduce y no hay que avisarle de un codigo nuevo. Va aparte de
// GlobalExceptionHandler porque cuenta la metrica, y ese handler se arma sin
// dependencias en los tests de cada controller. Antes que el:
// QueryTimeoutException no tiene otro handler y caeria en el 500.
// Un puesto detras de los handlers acotados por controller (revision de #587):
// este es global, y ellos van con HIGHEST_PRECEDENCE. Con el mismo orden Spring
// no garantiza cual mira primero, y un timeout en la reserva de desafio le
// cambiaria a Motor su {reason, code, message} por un ErrorApi.
/**
 * Answers a teacher or admin read that found no place or whose query ran past
 * its time cap: 503 with Retry-After, nothing written.
 */
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
@RestControllerAdvice
@RequiredArgsConstructor
public class AnalyticReadExceptionHandler {

    /** The same wait as a saturated pool: it is the same answer. */
    static final String RETRY_AFTER_SECONDS = "2";
    /**
     * Standard param of the shared error contract (tpi-accounting#247), in
     * camelCase.
     */
    private static final String RETRY_AFTER_PARAM = "retryAfterSeconds";
    /** The message of both: the front shows its own text for SERVICE_BUSY. */
    private static final String MESSAGE = "The service is busy. Try again.";

    /** Count of the reads rejected. */
    private final AnalyticReadMetrics metrics;

    /**
     * Every place for analytic reads stayed taken for the whole wait. The
     * limiter already counted it.
     * @param exception the rejection
     * @param request the request
     * @return 503 SERVICE_BUSY with Retry-After
     */
    @ExceptionHandler(AnalyticReadBusyException.class)
    public ResponseEntity<ErrorApi> handleBusy(AnalyticReadBusyException exception, HttpServletRequest request) {
        return busy(request);
    }

    // Solo las lecturas analiticas ponen un tope (AnalyticQueries). La de
    // Spring es la que traduce un repositorio
    // (AnalyticQueryTimeoutMySqlIntegrationTest); la de JPA, una consulta que
    // no paso por el proxy de un repositorio. Un timeout de otra ruta (hoy
    // ninguna lo pone) tambien responde 503, pero no se cuenta: la metrica es
    // de las lecturas que tienen lugar en el limitador.
    /**
     * A query ran past its time cap.
     * @param exception the timeout
     * @param request the request
     * @return 503 SERVICE_BUSY with Retry-After
     */
    @ExceptionHandler({QueryTimeoutException.class, jakarta.persistence.QueryTimeoutException.class})
    public ResponseEntity<ErrorApi> handleQueryTimeout(RuntimeException exception, HttpServletRequest request) {
        if (AnalyticReadLimiter.holdsPlace(request)) {
            metrics.countRejection(AnalyticReadMetrics.Reason.TIMEOUT);
        }
        log.warn("Query of {} {} ran past its time cap: {}", request.getMethod(), request.getRequestURI(),
                exception.getClass().getSimpleName());
        return busy(request);
    }

    private static ResponseEntity<ErrorApi> busy(HttpServletRequest request) {
        return ResponseEntity.status(ApiErrorCode.SERVICE_BUSY.status())
                .header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
                .body(ErrorApi.of(ApiErrorCode.SERVICE_BUSY, MESSAGE, request.getRequestURI(), Map.of(),
                        Map.of(RETRY_AFTER_PARAM, Integer.valueOf(RETRY_AFTER_SECONDS)), List.of()));
    }
}
