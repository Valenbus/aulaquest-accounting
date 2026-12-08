package ar.edu.utn.frc.tup.p4.exceptions.accounts;

import java.util.Objects;

/** Authorization boundary error; transport mapping belongs to the consuming adapter. */
public final class AccountAccessDeniedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Reason that prevented a verified authorization decision. */
    private final Reason reason;

    /** Distinguishes rejection from a missing or unavailable authorization dependency. */
    public enum Reason {
        /** No verified identity exists. */
        UNAUTHENTICATED,
        /** Verified actor lacks access. */
        FORBIDDEN,
        /** Courses or the verification dependency is unavailable. */
        DEPENDENCY_UNAVAILABLE,
        /** No verifiable policy has been agreed for this operation. */
        POLICY_UNAVAILABLE
    }

    /**
     * Creates an authorization error without sensitive actor/resource details.
     * @param denialReason explicit failure category
     */
    public AccountAccessDeniedException(Reason denialReason) {
        super("Account access could not be authorized");
        this.reason = Objects.requireNonNull(denialReason, "reason");
    }

    /** Preserves the dependency failure for diagnostics without exposing it to the HTTP caller. */
    public AccountAccessDeniedException(Reason denialReason, Throwable cause) {
        super("Account access could not be authorized", cause);
        this.reason = Objects.requireNonNull(denialReason, "reason");
    }

    /** @return explicit failure category */
    public Reason getReason() {
        return reason;
    }
}
