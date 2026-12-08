package ar.edu.utn.frc.tup.p4.exceptions.challenges;

import java.util.UUID;

/**
 * The attempt was already settled in this account. The orchestrator
 * translates it to LIQUIDATION_REJECTED with ATTEMPT_ALREADY_SETTLED.
 * Carries identifiers only.
 */
public final class AttemptAlreadySettledException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Account where the attempt was settled. */
    private final UUID accountId;

    /** Attempt identifier that was already settled. */
    private final String challengeId;

    /**
     * Creates an already-settled error.
     * @param account account where the attempt was settled
     * @param challenge attempt identifier that was already settled
     */
    public AttemptAlreadySettledException(UUID account, String challenge) {
        super("Attempt " + challenge + " already settled in account " + account);
        this.accountId = account;
        this.challengeId = challenge;
    }

    /**
     * Returns the account where the attempt was settled.
     * @return account identifier
     */
    public UUID getAccountId() {
        return accountId;
    }

    /**
     * Returns the attempt identifier that was already settled.
     * @return challenge identifier
     */
    public String getChallengeId() {
        return challengeId;
    }
}
