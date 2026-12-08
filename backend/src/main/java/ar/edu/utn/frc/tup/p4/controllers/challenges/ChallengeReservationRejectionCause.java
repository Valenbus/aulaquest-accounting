package ar.edu.utn.frc.tup.p4.controllers.challenges;

import ar.edu.utn.frc.tup.p4.dtos.AccountingErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.AccountingResultCode;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeReservationMetrics.Reason;
import org.springframework.http.HttpStatus;

/**
 * Each way {@code POST .../challenge-reservations} can refuse: the reason
 * Motor reads (it never changes), the code of the shared error contract
 * (tpi-accounting#247) and the HTTP status. INVALID_REQUEST has two causes,
 * because the code says what failed: a field or the whole body. The catalog
 * (docs/api_doc/error-catalog.md) lists every pair (ErrorCodeCatalogTest).
 */
@SuppressWarnings("PMD.CommentSize") // one line per cause
public enum ChallengeReservationRejectionCause {
    /** The account does not exist. */
    ACCOUNT_NOT_FOUND(Reason.ACCOUNT_NOT_FOUND, AccountingErrorCode.ACCOUNTING_ACCOUNT_NOT_FOUND),
    /** The account is inactive. */
    ACCOUNT_INACTIVE(Reason.ACCOUNT_INACTIVE, AccountingErrorCode.ACCOUNTING_ACCOUNT_INACTIVE),
    /** No life left to reserve. */
    INSUFFICIENT_LIVES(Reason.INSUFFICIENT_LIVES, AccountingErrorCode.ACCOUNTING_INSUFFICIENT_LIVES),
    /** The attempt already has a closure, or a hold that is no longer PENDING. */
    CHALLENGE_ALREADY_RESOLVED(Reason.CHALLENGE_ALREADY_RESOLVED,
            AccountingErrorCode.ACCOUNTING_CHALLENGE_ALREADY_RESOLVED),
    /** Two requests for the same attempt at once. */
    RESERVATION_IN_PROGRESS(Reason.RESERVATION_IN_PROGRESS, AccountingErrorCode.ACCOUNTING_RESERVATION_IN_PROGRESS),
    /**
     * An equipped item stopped being available. Same code as an item that
     * cannot be equipped: same meaning, so the front keeps one text.
     */
    ITEM_NOT_AVAILABLE(Reason.ITEM_NOT_AVAILABLE, AccountingResultCode.ACCOUNTING_ITEM_NOT_AVAILABLE.name(),
            HttpStatus.CONFLICT),
    /** The body was read but a field did not pass validation. */
    INVALID_FIELDS(Reason.INVALID_REQUEST, AccountingErrorCode.VALIDATION_ERROR),
    /** The body could not be read: broken JSON or a value of the wrong type. */
    UNREADABLE_BODY(Reason.INVALID_REQUEST, AccountingErrorCode.BAD_REQUEST);

    /** What Motor reads; never changes. */
    private final Reason motorReason;
    /** Code of the shared error contract. */
    private final String sharedCode;
    /** HTTP status of the answer. */
    private final HttpStatus httpStatus;

    ChallengeReservationRejectionCause(Reason reasonOfCause, AccountingErrorCode codeOfCause) {
        this(reasonOfCause, codeOfCause.name(), codeOfCause.status());
    }

    ChallengeReservationRejectionCause(Reason reasonOfCause, String codeOfCause, HttpStatus statusOfCause) {
        this.motorReason = reasonOfCause;
        this.sharedCode = codeOfCause;
        this.httpStatus = statusOfCause;
    }

    /**
     * Reason Motor reads.
     * @return the reason
     */
    public Reason reason() {
        return motorReason;
    }

    /**
     * Code of the shared error contract, from AccountingErrorCode or, for
     * ITEM_NOT_AVAILABLE, from AccountingResultCode.
     * @return the code
     */
    public String code() {
        return sharedCode;
    }

    /**
     * HTTP status of the answer.
     * @return the status
     */
    public HttpStatus status() {
        return httpStatus;
    }
}
