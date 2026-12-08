package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;

/** Why a whole operation was refused; nothing was written. */
public enum CoinGrantRejection {
    /** The same grant id came with another amount, reason or recipients. */
    ID_CONFLICT(ApiErrorCode.COIN_GRANT_ID_CONFLICT, "The grant id was already used with other data"),
    /** Courses archived the cohort. */
    COHORT_ARCHIVED(ApiErrorCode.COIN_GRANT_COHORT_ARCHIVED, "The cohort is archived"),
    /** Every requested student stayed out. */
    NO_ELIGIBLE_STUDENTS(ApiErrorCode.COIN_GRANT_NO_ELIGIBLE_STUDENTS, "No requested student can receive it"),
    /** A credit would pass the maximum balance. */
    BALANCE_OVERFLOW(ApiErrorCode.COIN_GRANT_BALANCE_OVERFLOW, "A balance would pass the maximum allowed"),
    /** The configuration turns debits off. */
    DEBIT_DISABLED(ApiErrorCode.COIN_GRANT_DEBIT_DISABLED, "Taking coins away is not enabled"),
    /** The configuration turns this kind of selection off. */
    TARGET_NOT_ALLOWED(ApiErrorCode.COIN_GRANT_TARGET_NOT_ALLOWED, "This kind of selection is not enabled"),
    /** The amount passes the configured limit. */
    AMOUNT_LIMIT_EXCEEDED(ApiErrorCode.COIN_GRANT_AMOUNT_LIMIT_EXCEEDED, "The amount is over the limit"),
    /** The students pass the configured limit. */
    TOO_MANY_STUDENTS(ApiErrorCode.COIN_GRANT_TOO_MANY_STUDENTS, "The operation is over the limit of students"),
    /** The manual grant to void does not exist in that cohort. */
    ENTRY_NOT_FOUND(ApiErrorCode.COIN_GRANT_ENTRY_NOT_FOUND, "The manual grant does not exist in this cohort"),
    /** The manual grant was already voided. */
    ALREADY_VOIDED(ApiErrorCode.COIN_GRANT_ALREADY_VOIDED, "The manual grant was already voided"),
    /** The void id came with another grant or reason. */
    VOID_ID_CONFLICT(ApiErrorCode.COIN_GRANT_VOID_ID_CONFLICT, "The void id was already used with other data"),
    /** Voiding a credit would take coins already spent or reserved. */
    VOID_INSUFFICIENT_BALANCE(ApiErrorCode.COIN_GRANT_VOID_INSUFFICIENT_BALANCE,
            "The student no longer has those coins available"),
    /** Voiding a debit would pass the maximum balance. */
    VOID_BALANCE_OVERFLOW(ApiErrorCode.COIN_GRANT_VOID_BALANCE_OVERFLOW, "The balance would pass the maximum allowed"),
    /** A professor tried to void a grant someone else made. */
    VOID_NOT_AUTHOR(ApiErrorCode.COIN_GRANT_VOID_NOT_AUTHOR, "A professor may only void a grant they made");

    /** Cause of the HTTP error. */
    private final ApiErrorCode cause;
    /** Text for the client, without internal detail. */
    private final String text;

    CoinGrantRejection(ApiErrorCode errorCause, String message) {
        this.cause = errorCause;
        this.text = message;
    }

    /** @return cause of the HTTP error */
    public ApiErrorCode errorCode() {
        return cause;
    }

    /** @return text for the client */
    public String message() {
        return text;
    }
}
