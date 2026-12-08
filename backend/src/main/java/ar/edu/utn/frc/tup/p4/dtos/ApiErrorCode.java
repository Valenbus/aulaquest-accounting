package ar.edu.utn.frc.tup.p4.dtos;

import org.springframework.http.HttpStatus;

/**
 * Cause of an HTTP error. Its name is the value of the error field of
 * ErrorApi, the one the front reads today, and it never changes while the
 * front migrates; each cause also carries its code under the shared error
 * contract (tpi-accounting#247), which fixes the HTTP status. Several causes
 * can share a code: INVALID_QUERY and INVALID_PARAMETER are both
 * VALIDATION_ERROR. ErrorApi.of and BusinessException only accept this enum,
 * so a cause written by hand does not compile. The catalog is
 * docs/api_doc/error-catalog.md (ErrorCodeCatalogTest). The rejections of
 * challenge-reservations ({reason, code, message}) have their own causes in
 * ChallengeReservationRejectionCause; the reasons of Kafka rejections are
 * other contracts and are not listed here.
 */
@SuppressWarnings("PMD.CommentSize") // one line per cause of the contract
public enum ApiErrorCode {
    /** No valid Gateway identity, or the person's session expired. */
    UNAUTHENTICATED(AccountingErrorCode.UNAUTHENTICATED),
    /** The caller's role or assignment does not allow the request. */
    ACCESS_FORBIDDEN(AccountingErrorCode.FORBIDDEN),
    /** The organization the query asserts is not the one of the caller. */
    ORGANIZATION_MISMATCH(AccountingErrorCode.FORBIDDEN, "organization-mismatch"),
    /** A service called a tenant route without the organization header. */
    ORGANIZATION_REQUIRED(AccountingErrorCode.FORBIDDEN, "organization-required"),
    /** No account exists for that student and course. */
    ACCOUNT_NOT_FOUND(AccountingErrorCode.ACCOUNTING_ACCOUNT_NOT_FOUND),
    /** The student is enrolled but the account is still being created. */
    ACCOUNT_NOT_YET_PROVISIONED(AccountingErrorCode.ACCOUNTING_ACCOUNT_PROVISIONING),
    /** The account exists but is no longer active. */
    ACCOUNT_INACTIVE(AccountingErrorCode.ACCOUNTING_ACCOUNT_INACTIVE),
    /** No coin hold has that identifier. */
    HOLD_NOT_FOUND(AccountingErrorCode.ACCOUNTING_COIN_HOLD_NOT_FOUND),
    /** The available balance does not cover the hold amount. */
    INSUFFICIENT_BALANCE(AccountingErrorCode.ACCOUNTING_INSUFFICIENT_BALANCE),
    /** The order already has a hold. */
    HOLD_ALREADY_EXISTS(AccountingErrorCode.ACCOUNTING_HOLD_ALREADY_EXISTS),
    /** The hold is no longer PENDING or has expired. */
    INVALID_HOLD_STATE(AccountingErrorCode.ACCOUNTING_INVALID_HOLD_STATE),
    /** The hold amount is not positive. */
    INVALID_AMOUNT(AccountingErrorCode.ACCOUNTING_INVALID_AMOUNT),
    /** Only DIRECT_PURCHASE is accepted over HTTP. */
    INVALID_ORDER_TYPE(AccountingErrorCode.ACCOUNTING_INVALID_ORDER_TYPE),
    /** The TTL is invalid or not accepted. */
    INVALID_TTL(AccountingErrorCode.ACCOUNTING_INVALID_TTL),
    /** The request_id was already used for a different operation. */
    REQUEST_ID_CONFLICT(AccountingErrorCode.ACCOUNTING_REQUEST_ID_CONFLICT),
    /** Missing field, malformed body or id without UUID format. */
    MALFORMED_COMMAND(AccountingErrorCode.BAD_REQUEST),
    /** No life hold has that identifier. */
    LIFE_HOLD_NOT_FOUND(AccountingErrorCode.ACCOUNTING_LIFE_HOLD_NOT_FOUND),
    /** The chest attempt was already used with other data. */
    CHEST_ATTEMPT_CONFLICT(AccountingErrorCode.ACCOUNTING_CHEST_ATTEMPT_CONFLICT),
    /** The chest reward is above the limit of one reward. */
    CHEST_REWARD_AMOUNT_TOO_LARGE(AccountingErrorCode.ACCOUNTING_CHEST_REWARD_AMOUNT_TOO_LARGE),
    /** The chest reward would take the balance above the maximum. */
    CHEST_REWARD_BALANCE_OVERFLOW(AccountingErrorCode.ACCOUNTING_CHEST_REWARD_BALANCE_OVERFLOW),
    /** The grant identifier was already used with other data. */
    COIN_GRANT_ID_CONFLICT(AccountingErrorCode.ACCOUNTING_COIN_GRANT_ID_CONFLICT),
    /** Coins cannot be moved by hand in an archived cohort. */
    COIN_GRANT_COHORT_ARCHIVED(AccountingErrorCode.ACCOUNTING_COIN_GRANT_COHORT_ARCHIVED),
    /** No requested student can receive the movement. */
    COIN_GRANT_NO_ELIGIBLE_STUDENTS(AccountingErrorCode.ACCOUNTING_COIN_GRANT_NO_ELIGIBLE_STUDENTS),
    /** A credit would leave a balance over the maximum of the column. */
    COIN_GRANT_BALANCE_OVERFLOW(AccountingErrorCode.ACCOUNTING_COIN_GRANT_BALANCE_OVERFLOW),
    /** Debits by hand are turned off. */
    COIN_GRANT_DEBIT_DISABLED(AccountingErrorCode.ACCOUNTING_COIN_GRANT_DEBIT_DISABLED),
    /** The kind of recipient selection is turned off. */
    COIN_GRANT_TARGET_NOT_ALLOWED(AccountingErrorCode.ACCOUNTING_COIN_GRANT_TARGET_NOT_ALLOWED),
    /** The amount is over the configured limit per student. */
    COIN_GRANT_AMOUNT_LIMIT_EXCEEDED(AccountingErrorCode.ACCOUNTING_COIN_GRANT_AMOUNT_LIMIT_EXCEEDED),
    /** The operation is over the configured limit of students. */
    COIN_GRANT_TOO_MANY_STUDENTS(AccountingErrorCode.ACCOUNTING_COIN_GRANT_TOO_MANY_STUDENTS),
    /** The manual grant to void does not exist in that cohort. */
    COIN_GRANT_ENTRY_NOT_FOUND(AccountingErrorCode.ACCOUNTING_COIN_GRANT_ENTRY_NOT_FOUND),
    /** The manual grant was already voided. */
    COIN_GRANT_ALREADY_VOIDED(AccountingErrorCode.ACCOUNTING_COIN_GRANT_ALREADY_VOIDED),
    /** The void id was already used with another grant or reason. */
    COIN_GRANT_VOID_ID_CONFLICT(AccountingErrorCode.ACCOUNTING_COIN_GRANT_VOID_ID_CONFLICT),
    /** Voiding a credit would take coins the student already spent or reserved. */
    COIN_GRANT_VOID_INSUFFICIENT_BALANCE(AccountingErrorCode.ACCOUNTING_COIN_GRANT_VOID_INSUFFICIENT_BALANCE),
    /** Voiding a debit would leave a balance over the maximum. */
    COIN_GRANT_VOID_BALANCE_OVERFLOW(AccountingErrorCode.ACCOUNTING_COIN_GRANT_VOID_BALANCE_OVERFLOW),
    /** A professor may only void a grant they made themselves. */
    COIN_GRANT_VOID_NOT_AUTHOR(AccountingErrorCode.ACCOUNTING_COIN_GRANT_VOID_NOT_AUTHOR),
    /** The route does not exist. */
    RESOURCE_NOT_FOUND(AccountingErrorCode.ROUTE_NOT_FOUND),
    /** The route exists but not with that HTTP method. */
    METHOD_NOT_ALLOWED(AccountingErrorCode.METHOD_NOT_ALLOWED),
    /** The Content-Type of the body is not accepted. */
    UNSUPPORTED_MEDIA_TYPE(AccountingErrorCode.UNSUPPORTED_MEDIA_TYPE),
    /** The route cannot answer in any type the Accept header allows. */
    NOT_ACCEPTABLE(AccountingErrorCode.NOT_ACCEPTABLE),
    /** A path or query parameter could not be converted, such as a malformed date. */
    INVALID_PARAMETER(AccountingErrorCode.VALIDATION_ERROR),
    /** Page, size, time window or batch size out of range. */
    INVALID_QUERY(AccountingErrorCode.VALIDATION_ERROR),
    /** The body is not valid JSON or does not match the expected shape. */
    INVALID_REQUEST_BODY(AccountingErrorCode.BAD_REQUEST),
    /** The URL is not allowed: the security firewall rejected it before any route (API-04). */
    REQUEST_REJECTED(AccountingErrorCode.BAD_REQUEST),
    /** Bean Validation failed, or a required parameter or header is missing. */
    VALIDATION_ERROR(AccountingErrorCode.VALIDATION_ERROR),
    /** Another operation holds the same account; retry after Retry-After. */
    RESOURCE_BUSY(AccountingErrorCode.ACCOUNTING_ACCOUNT_BUSY),
    /** No database connection was free in time; retry after Retry-After. */
    SERVICE_BUSY(AccountingErrorCode.SERVICE_UNAVAILABLE),
    /** Another service (Courses, Backoffice) could not be reached. */
    DEPENDENCY_UNAVAILABLE(AccountingErrorCode.SERVICE_UNAVAILABLE),
    /** Another service answered something Accounting could not use. */
    DEPENDENCY_ERROR(AccountingErrorCode.BAD_GATEWAY),
    /** No verifiable access policy exists for the operation. Mapped, but no flow raises it today. */
    POLICY_UNAVAILABLE(AccountingErrorCode.SERVICE_UNAVAILABLE),
    /** The stored PAR-12 row is unusable. */
    LIFE_PARAMETERS_UNAVAILABLE(AccountingErrorCode.ACCOUNTING_LIFE_PARAMETERS_UNAVAILABLE),
    /** An error nobody foresaw; the detail is only in the log. */
    INTERNAL_ERROR(AccountingErrorCode.INTERNAL_ERROR);

    /** Code of the cause under the shared error contract. */
    private final AccountingErrorCode sharedCode;

    /** RFC 9457 type: about:blank unless the platform names it with a slug. */
    private final String typeUri;

    ApiErrorCode(AccountingErrorCode codeOfCause) {
        this(codeOfCause, null);
    }

    // The two organization errors are a platform-wide contract (ORG-PARAMS plan, section 2):
    // the type is the absolute URI of the slug, not about:blank.
    ApiErrorCode(AccountingErrorCode codeOfCause, String typeSlug) {
        this.sharedCode = codeOfCause;
        this.typeUri = typeSlug == null ? ErrorApi.PROBLEM_TYPE : Types.BASE + typeSlug;
    }

    /**
     * RFC 9457 type of this cause.
     * @return about:blank, or the absolute URI of the platform slug
     */
    public String problemType() {
        return typeUri;
    }

    /**
     * Code of this cause under the shared error contract.
     * @return the code
     */
    public AccountingErrorCode code() {
        return sharedCode;
    }

    /**
     * HTTP status of this cause, the one of its code.
     * @return the status
     */
    public HttpStatus status() {
        return sharedCode.status();
    }

    /** Holder of the base URI, because an enum constant cannot read a static field of its own enum. */
    private static final class Types {
        /** Base of the platform's error type URIs. */
        static final String BASE = "https://tpi.utn.frc/errors/";
    }
}
