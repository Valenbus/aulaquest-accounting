package ar.edu.utn.frc.tup.p4.exceptions.accounts;

import java.util.Objects;
import java.util.UUID;

/** Canonical error for an operation that requires an active account. */
public final class AccountInactiveException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Identifier of the existing inactive account, when available. */
    private final UUID accountId;

    /** Creates an error when an account query does not expose its identifier. */
    public AccountInactiveException() {
        super("Account is inactive");
        this.accountId = null;
    }

    /**
     * Creates an error when an operation explicitly requires an active account.
     * @param inactiveAccountId identifier of the inactive account
     */
    public AccountInactiveException(UUID inactiveAccountId) {
        super("Account is inactive");
        this.accountId = Objects.requireNonNull(inactiveAccountId, "accountId");
    }

    /** @return identifier of the inactive account, or {@code null} when unavailable */
    public UUID getAccountId() {
        return accountId;
    }
}
