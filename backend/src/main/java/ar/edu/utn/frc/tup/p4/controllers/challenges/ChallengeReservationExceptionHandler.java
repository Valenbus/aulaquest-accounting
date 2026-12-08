package ar.edu.utn.frc.tup.p4.controllers.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationRejection;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.BlankIdentifierException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyAbortedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadySettledException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.ItemNotAvailableException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.InsufficientLivesException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldAlreadyExistsException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeReservationMetrics;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

import java.util.stream.Collectors;

/**
 * Errores de {@code POST .../challenge-reservations} en la forma fija que pide
 * el contrato de Motor ({@code {reason, code, message}}), no el {@code ErrorApi}
 * genérico del resto del servicio. Solo cubre este controller y tiene
 * precedencia sobre el handler global para él.
 * <p><b>Motor:</b> {@code CHALLENGE_ALREADY_RESOLVED} (hold no PENDING o
 * intento con cierre), {@code RESERVATION_IN_PROGRESS} (dos pedidos casi simultáneos
 * del mismo {@code challengeId}) e {@code INVALID_REQUEST} (cuerpo inválido)
 * los usa Motor según su código (develop 895ae75, leído el 2026-10-15), sin
 * acuerdo escrito. {@code ITEM_NOT_AVAILABLE} venía del contrato por evento.
 * <p>Cada rechazo lleva además el {@code code} del contrato común de errores
 * (#247), sin tocar {@code reason}: la tabla de motivos, códigos y HTTP está
 * en {@link ChallengeReservationRejectionCause}.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
@RestControllerAdvice(assignableTypes = ChallengeReservationController.class)
@SuppressWarnings("PMD.CommentSize")
public final class ChallengeReservationExceptionHandler {

    /** Mensaje fijo de todo CHALLENGE_ALREADY_RESOLVED: sin ids ni datos internos. */
    private static final String ALREADY_RESOLVED_MESSAGE = "Attempt is already resolved";

    /** Mensaje fijo de la contención de lock: sin datos internos. */
    private static final String LOCK_BUSY_MESSAGE = "The account is busy with another operation. Try again.";

    /** Segundos que Motor espera antes de reintentar. */
    private static final String RETRY_AFTER_SECONDS = "1";

    /** Cuenta cada rechazo con el motivo que recibe Motor (Motor no lo lee: responde 503). */
    private final ChallengeReservationMetrics metrics;

    /**
     * La cuenta no existe. Mismo motivo que usaría el handler global, pero en
     * la forma {@code {reason, code, message}} que espera Motor para este endpoint.
     * @param exception el error de {@code AccountAccessService}
     * @return 404 en la forma fija del contrato
     */
    @ExceptionHandler(AccountNotFoundException.class)
    public ResponseEntity<ChallengeReservationRejection> handleAccountNotFound(AccountNotFoundException exception) {
        return rejection(ChallengeReservationRejectionCause.ACCOUNT_NOT_FOUND, exception.getMessage());
    }

    /**
     * La cuenta existe pero está inactiva.
     * @param exception el error de {@code createLifeHold}
     * @return 409 en la forma fija del contrato
     */
    @ExceptionHandler(AccountInactiveException.class)
    public ResponseEntity<ChallengeReservationRejection> handleAccountInactive(AccountInactiveException exception) {
        return rejection(ChallengeReservationRejectionCause.ACCOUNT_INACTIVE, exception.getMessage());
    }

    /**
     * No hay una vida disponible para reservar. Mismo {@code reason} del
     * ejemplo del contrato de Motor.
     * @param exception el error de {@code createLifeHold}
     * @return 409 en la forma fija del contrato
     */
    @ExceptionHandler(InsufficientLivesException.class)
    public ResponseEntity<ChallengeReservationRejection> handleInsufficientLives(
            InsufficientLivesException exception) {
        return rejection(ChallengeReservationRejectionCause.INSUFFICIENT_LIVES, exception.getMessage());
    }

    /**
     * Ya existe un hold para ese {@code challengeId}, pero no está PENDING: ese
     * {@code challengeId} quedó resuelto, no es un reintento válido. El mensaje
     * es fijo, el mismo que el del cierre registrado: no lleva ids.
     * @return 409 en la forma fija del contrato
     */
    @ExceptionHandler(LifeHoldInvalidStateException.class)
    public ResponseEntity<ChallengeReservationRejection> handleLifeHoldInvalidState() {
        return rejection(ChallengeReservationRejectionCause.CHALLENGE_ALREADY_RESOLVED, ALREADY_RESOLVED_MESSAGE);
    }

    /**
     * El intento ya tiene un cierre registrado, de liquidación o de anulación,
     * con o sin hold: ese {@code challengeId} quedó resuelto. Mismo motivo que
     * un hold no PENDING. El mensaje es fijo: no lleva ids ni datos internos.
     * @return 409 en la forma fija del contrato
     */
    @ExceptionHandler({AttemptAlreadySettledException.class, AttemptAlreadyAbortedException.class})
    public ResponseEntity<ChallengeReservationRejection> handleAttemptAlreadyClosed() {
        return rejection(ChallengeReservationRejectionCause.CHALLENGE_ALREADY_RESOLVED, ALREADY_RESOLVED_MESSAGE);
    }

    /**
     * Un ítem equipado dejó de estar disponible entre la lectura sin lock del
     * orquestador y la reserva con lock (por ejemplo, el alumno lo desequipó).
     * La transacción revierte entera: no queda ni el hold ni ítems reservados.
     * @param exception el error de {@code reserveItemsForChallenge}
     * @return 409 en la forma fija del contrato
     */
    @ExceptionHandler(ItemNotAvailableException.class)
    public ResponseEntity<ChallengeReservationRejection> handleItemNotAvailable(ItemNotAvailableException exception) {
        return rejection(ChallengeReservationRejectionCause.ITEM_NOT_AVAILABLE, exception.getMessage());
    }

    /**
     * El cuerpo no pasa Bean Validation. Mismo 400 que el handler global, pero
     * en la forma fija del contrato, con los campos inválidos en el mensaje.
     * @param exception el error de validación de Spring
     * @return 400 en la forma fija del contrato
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ChallengeReservationRejection> handleInvalidBody(MethodArgumentNotValidException exception) {
        String fields = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return rejection(ChallengeReservationRejectionCause.INVALID_FIELDS, "Request validation failed: " + fields);
    }

    /**
     * Rejects a release whose body does not identify the path attempt.
     * @param exception request failure and status
     * @return 400 in the reservation rejection format
     */
    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public ResponseEntity<ChallengeReservationRejection> handleInvalidRelease(
            org.springframework.web.server.ResponseStatusException exception) {
        if (exception.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
            return ResponseEntity.notFound().build();
        }
        return rejection(ChallengeReservationRejectionCause.INVALID_FIELDS, exception.getReason());
    }

    /** @return a reservation-format error when the course or the student is blank */
    @ExceptionHandler(BlankIdentifierException.class)
    public ResponseEntity<ChallengeReservationRejection> handleBlankIdentifier() {
        return rejection(ChallengeReservationRejectionCause.INVALID_FIELDS, "Student and course are required");
    }

    /** @return a reservation-format error when a path parameter has an invalid type */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ChallengeReservationRejection> handleInvalidPath() {
        return rejection(ChallengeReservationRejectionCause.INVALID_FIELDS, "Request path is invalid");
    }

    /**
     * El cuerpo no se puede leer (JSON mal formado o tipo incorrecto).
     * @param exception el error de lectura de Spring
     * @return 400 en la forma fija del contrato
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ChallengeReservationRejection> handleUnreadableBody(
            HttpMessageNotReadableException exception) {
        return rejection(ChallengeReservationRejectionCause.UNREADABLE_BODY, "Request body is invalid");
    }

    /**
     * Red de seguridad: ya existe un hold para ese {@code challengeId} cuando
     * {@code createLifeHold} va a insertar. El orquestador bloquea la cuenta
     * antes de leer, así que un pedido simultáneo para el mismo
     * {@code challengeId} ve el hold del otro y recibe la misma respuesta; este
     * caso no debería darse. Para Motor significa "reintentá", no "rechazado".
     * @param exception el error de {@code createLifeHold}
     * @return 409 en la forma fija del contrato
     */
    @ExceptionHandler(LifeHoldAlreadyExistsException.class)
    public ResponseEntity<ChallengeReservationRejection> handleLifeHoldAlreadyExists(
            LifeHoldAlreadyExistsException exception) {
        return rejection(ChallengeReservationRejectionCause.RESERVATION_IN_PROGRESS, exception.getMessage());
    }

    /**
     * Otra operación tuvo la cuenta tomada más que la espera de lock, o MySQL
     * eligió esta transacción como víctima de un deadlock. Se revirtió entera:
     * no se escribió nada y reintentar es seguro. Motor reintenta por el texto
     * exacto del motivo.
     * @return 503 con {@code Retry-After} en la forma fija del contrato
     */
    @ExceptionHandler({PessimisticLockingFailureException.class, PessimisticLockException.class,
            LockTimeoutException.class})
    public ResponseEntity<ChallengeReservationRejection> handleLockContention() {
        ResponseEntity<ChallengeReservationRejection> busy = rejection(
                ChallengeReservationRejectionCause.RESERVATION_IN_PROGRESS, LOCK_BUSY_MESSAGE);
        return ResponseEntity.status(busy.getStatusCode())
                .header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
                .body(busy.getBody());
    }

    private ResponseEntity<ChallengeReservationRejection> rejection(ChallengeReservationRejectionCause cause,
            String message) {
        if (isReservationRequest()) {
            metrics.rejected(cause.reason());
        }
        return ResponseEntity.status(cause.status())
                .body(new ChallengeReservationRejection(cause.reason().name(), cause.code(), message));
    }

    private static boolean isReservationRequest() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return false;
        }
        Object pattern = attributes.getRequest().getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern != null && pattern.toString().endsWith("/challenge-reservations");
    }
}
