package ar.edu.utn.frc.tup.p4.exceptions.lifeholds;

import java.util.Objects;
import java.util.UUID;

/**
 * The requested life hold does not exist. A hold that exists but is no longer
 * PENDING is a LifeHoldInvalidStateException instead, so a late operation can
 * be told apart from a missing hold.
 */
public final class LifeHoldNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Identifier not found, or null when searched by account and challenge. */
    private final UUID lifeHoldId;

    /** Account searched, or null when searched by identifier. */
    private final UUID accountId;

    /** Challenge searched, or null when searched by identifier. */
    private final String challengeId;

    /**
     * Creates the error for a missing hold identifier.
     * @param missingHoldId identifier that was not found
     */
    public LifeHoldNotFoundException(UUID missingHoldId) {
        super("Life hold not found");
        this.lifeHoldId = Objects.requireNonNull(missingHoldId, "lifeHoldId");
        this.accountId = null;
        this.challengeId = null;
    }

    /**
     * Creates the error for an account and challenge without any hold.
     * @param searchedAccountId account searched
     * @param searchedChallengeId challenge searched
     */
    public LifeHoldNotFoundException(UUID searchedAccountId, String searchedChallengeId) {
        super("Life hold not found for this account and challenge");
        this.lifeHoldId = null;
        this.accountId = Objects.requireNonNull(searchedAccountId, "accountId");
        this.challengeId = Objects.requireNonNull(searchedChallengeId, "challengeId");
    }

    /** @return identifier not found, or null when searched by account and challenge */
    public UUID getLifeHoldId() {
        return lifeHoldId;
    }

    /** @return account searched, or null when searched by identifier */
    public UUID getAccountId() {
        return accountId;
    }

    /** @return challenge searched, or null when searched by identifier */
    public String getChallengeId() {
        return challengeId;
    }
}
