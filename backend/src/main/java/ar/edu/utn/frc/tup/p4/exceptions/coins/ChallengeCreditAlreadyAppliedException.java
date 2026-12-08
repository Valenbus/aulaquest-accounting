package ar.edu.utn.frc.tup.p4.exceptions.coins;

import java.util.UUID;

/**
 * The attempt already credited its coins to the account.
 * Public, typed exception that ChallengeResolutionServiceImpl translates to
 * LIQUIDATION_REJECTED with reason ATTEMPT_ALREADY_SETTLED.
 * Carries identifiers only, no personal data.
 */
public final class ChallengeCreditAlreadyAppliedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Account that already received the credit. */
    private final UUID accountId;

    /** Attempt identifier that already credited. */
    private final String challengeId;

    /**
     * Creates an already-credited error.
     * @param account account that already received the credit
     * @param challenge attempt identifier that already credited
     */
    public ChallengeCreditAlreadyAppliedException(UUID account, String challenge) {
        super("Challenge credit already applied for account " + account + " and challenge " + challenge);
        this.accountId = account;
        this.challengeId = challenge;
    }

    /**
     * Returns the account that already received the credit.
     * @return account identifier
     */
    public UUID getAccountId() {
        return accountId;
    }

    /**
     * Returns the attempt identifier that already credited.
     * @return challenge identifier
     */
    public String getChallengeId() {
        return challengeId;
    }
}
