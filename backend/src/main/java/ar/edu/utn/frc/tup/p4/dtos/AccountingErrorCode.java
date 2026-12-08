package ar.edu.utn.frc.tup.p4.dtos;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;

/**
 * Value of the code field of ErrorApi: the identifier the front uses to pick
 * the text, under the error contract shared by the 13 services
 * (tpi-accounting#247). Business codes carry the ACCOUNTING_ prefix; the rest
 * are the generic codes of that contract and mean the same in every service.
 * A code is never renamed nor reused: one that stops being emitted is
 * deprecated. Only codes Accounting emits are listed. The catalog is
 * docs/api_doc/error-catalog.md (ErrorCodeCatalogTest).
 */
@SuppressWarnings("PMD.CommentSize") // one line per code of the contract
@Schema(enumAsRef = true)
public enum AccountingErrorCode {
    /** No account for the student in the course. */
    ACCOUNTING_ACCOUNT_NOT_FOUND(HttpStatus.NOT_FOUND),
    /** The student is enrolled but the account is still being created. */
    ACCOUNTING_ACCOUNT_PROVISIONING(HttpStatus.NOT_FOUND),
    /** The account exists but is no longer active. */
    ACCOUNTING_ACCOUNT_INACTIVE(HttpStatus.CONFLICT),
    /** No coin hold has that identifier. */
    ACCOUNTING_COIN_HOLD_NOT_FOUND(HttpStatus.NOT_FOUND),
    /** The available balance does not cover the hold amount. */
    ACCOUNTING_INSUFFICIENT_BALANCE(HttpStatus.CONFLICT),
    /** The order already has a hold. */
    ACCOUNTING_HOLD_ALREADY_EXISTS(HttpStatus.CONFLICT),
    /** The hold is no longer PENDING or has expired. */
    ACCOUNTING_INVALID_HOLD_STATE(HttpStatus.CONFLICT),
    /** The hold amount is not positive. */
    ACCOUNTING_INVALID_AMOUNT(HttpStatus.UNPROCESSABLE_CONTENT),
    /** Only DIRECT_PURCHASE is accepted over HTTP. */
    ACCOUNTING_INVALID_ORDER_TYPE(HttpStatus.UNPROCESSABLE_CONTENT),
    /** The TTL is invalid or not accepted. */
    ACCOUNTING_INVALID_TTL(HttpStatus.UNPROCESSABLE_CONTENT),
    /** The request_id was already used for a different operation. */
    ACCOUNTING_REQUEST_ID_CONFLICT(HttpStatus.CONFLICT),
    /** No life hold has that identifier. */
    ACCOUNTING_LIFE_HOLD_NOT_FOUND(HttpStatus.NOT_FOUND),
    /** Another operation holds the same account; params.retryAfterSeconds says when to retry. */
    ACCOUNTING_ACCOUNT_BUSY(HttpStatus.SERVICE_UNAVAILABLE),
    /** A challenge reservation found no life to reserve. Only Motor calls that endpoint. */
    ACCOUNTING_INSUFFICIENT_LIVES(HttpStatus.CONFLICT),
    /** The attempt already has a closure or a hold that is no longer PENDING. */
    ACCOUNTING_CHALLENGE_ALREADY_RESOLVED(HttpStatus.CONFLICT),
    /** The chest attempt was already used with another student, course or amount. */
    ACCOUNTING_CHEST_ATTEMPT_CONFLICT(HttpStatus.CONFLICT),
    /** The chest reward is above app.coins.chest-reward.max-amount: a 400, final for the chest backend. */
    ACCOUNTING_CHEST_REWARD_AMOUNT_TOO_LARGE(HttpStatus.BAD_REQUEST),
    /** The chest reward would take the balance above 9,999,999,999.99. */
    ACCOUNTING_CHEST_REWARD_BALANCE_OVERFLOW(HttpStatus.UNPROCESSABLE_CONTENT),
    /** The grant identifier was already used with another amount, reason or recipients. */
    ACCOUNTING_COIN_GRANT_ID_CONFLICT(HttpStatus.CONFLICT),
    /** Coins cannot be moved by hand in an archived cohort. */
    ACCOUNTING_COIN_GRANT_COHORT_ARCHIVED(HttpStatus.CONFLICT),
    /** No requested student can receive the movement. */
    ACCOUNTING_COIN_GRANT_NO_ELIGIBLE_STUDENTS(HttpStatus.UNPROCESSABLE_CONTENT),
    /** A credit would leave a balance over the maximum of the column; nobody was credited. */
    ACCOUNTING_COIN_GRANT_BALANCE_OVERFLOW(HttpStatus.UNPROCESSABLE_CONTENT),
    /** Debits by hand are turned off. */
    ACCOUNTING_COIN_GRANT_DEBIT_DISABLED(HttpStatus.UNPROCESSABLE_CONTENT),
    /** The kind of recipient selection is turned off. */
    ACCOUNTING_COIN_GRANT_TARGET_NOT_ALLOWED(HttpStatus.UNPROCESSABLE_CONTENT),
    /** The amount is over the configured limit per student. */
    ACCOUNTING_COIN_GRANT_AMOUNT_LIMIT_EXCEEDED(HttpStatus.UNPROCESSABLE_CONTENT),
    /** The operation is over the configured limit of students. */
    ACCOUNTING_COIN_GRANT_TOO_MANY_STUDENTS(HttpStatus.UNPROCESSABLE_CONTENT),
    /** The manual grant to void does not exist in that cohort. */
    ACCOUNTING_COIN_GRANT_ENTRY_NOT_FOUND(HttpStatus.NOT_FOUND),
    /** The manual grant was already voided. */
    ACCOUNTING_COIN_GRANT_ALREADY_VOIDED(HttpStatus.CONFLICT),
    /** The void id was already used with another grant or reason. */
    ACCOUNTING_COIN_GRANT_VOID_ID_CONFLICT(HttpStatus.CONFLICT),
    /** Voiding a credit would take coins the student already spent or reserved. */
    ACCOUNTING_COIN_GRANT_VOID_INSUFFICIENT_BALANCE(HttpStatus.UNPROCESSABLE_CONTENT),
    /** Voiding a debit would leave a balance over the maximum of the column. */
    ACCOUNTING_COIN_GRANT_VOID_BALANCE_OVERFLOW(HttpStatus.UNPROCESSABLE_CONTENT),
    /** A professor may only void a grant they made themselves. */
    ACCOUNTING_COIN_GRANT_VOID_NOT_AUTHOR(HttpStatus.FORBIDDEN),
    /** The account is busy with another operation: transient, retry. */
    ACCOUNTING_RESERVATION_IN_PROGRESS(HttpStatus.SERVICE_UNAVAILABLE),
    /** The stored PAR-12 row is unusable. It is our data, not Backoffice being down. */
    ACCOUNTING_LIFE_PARAMETERS_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE),
    /** Invalid fields or parameters; one entry per field in errors. */
    VALIDATION_ERROR(HttpStatus.BAD_REQUEST),
    /** The body could not be read. */
    BAD_REQUEST(HttpStatus.BAD_REQUEST),
    /** No valid Gateway identity, or the person's session expired. */
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED),
    /** The role, scope or assignment does not allow the request. */
    FORBIDDEN(HttpStatus.FORBIDDEN),
    /** The route does not exist. */
    ROUTE_NOT_FOUND(HttpStatus.NOT_FOUND),
    /** The route exists but not with that method; params.method and params.allowed. */
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED),
    /** The Content-Type is not accepted; params.allowed. */
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE),
    /** The route cannot answer in any type the Accept allows; params.allowed. */
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE),
    /** Another service is down or not configured; params.dependency. */
    SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE),
    /** Another service answered something unusable; params.dependency. */
    BAD_GATEWAY(HttpStatus.BAD_GATEWAY),
    /** An error nobody foresaw; the detail is only in the log. */
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR);

    /** HTTP status that always goes with the code. */
    private final HttpStatus httpStatus;

    AccountingErrorCode(HttpStatus statusOfCode) {
        this.httpStatus = statusOfCode;
    }

    /**
     * HTTP status that always goes with this code.
     * @return the status
     */
    public HttpStatus status() {
        return httpStatus;
    }
}
