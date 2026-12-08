package ar.edu.utn.frc.tup.p4.exceptions.lifeholds;

import java.util.Objects;
import java.util.UUID;

/**
 * A life hold already exists for the same account and challenge.
 * A challenge owns a single hold forever, in any status
 * (team decision 2026-09-22).
 * Not a business rejection: RejectionReason is a contract with Motor.
 */
public final class LifeHoldAlreadyExistsException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Account that already has the hold. */
    private final UUID accountId;

    /** Challenge that already has the hold. */
    private final String challengeId;

    /**
     * Creates the error for a duplicated hold, in any status.
     * @param existingAccountId account that already has the hold
     * @param existingChallengeId challenge that already has the hold
     */
    public LifeHoldAlreadyExistsException(UUID existingAccountId, String existingChallengeId) {
        super("A life hold already exists for this account and challenge");
        this.accountId = Objects.requireNonNull(existingAccountId, "accountId");
        this.challengeId = Objects.requireNonNull(existingChallengeId, "challengeId");
    }

    /** @return account that already has the hold */
    public UUID getAccountId() {
        return accountId;
    }

    /** @return challenge that already has the hold */
    public String getChallengeId() {
        return challengeId;
    }
}
