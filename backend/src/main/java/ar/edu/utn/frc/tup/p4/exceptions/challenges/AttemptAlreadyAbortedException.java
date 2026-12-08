package ar.edu.utn.frc.tup.p4.exceptions.challenges;

import java.util.UUID;

/**
 * The attempt was already aborted in this account. The orchestrator
 * translates it to LIQUIDATION_REJECTED with ATTEMPT_ALREADY_ABORTED.
 * Carries identifiers only.
 */
public final class AttemptAlreadyAbortedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Account where the attempt was aborted. */
    private final UUID accountId;

    /** Attempt identifier that was already aborted. */
    private final String challengeId;

    /**
     * Creates an already-aborted error.
     * @param account account where the attempt was aborted
     * @param challenge attempt identifier that was already aborted
     */
    public AttemptAlreadyAbortedException(UUID account, String challenge) {
        super("Attempt " + challenge + " already aborted in account " + account);
        this.accountId = account;
        this.challengeId = challenge;
    }

    /**
     * Returns the account where the attempt was aborted.
     * @return account identifier
     */
    public UUID getAccountId() {
        return accountId;
    }

    /**
     * Returns the attempt identifier that was already aborted.
     * @return challenge identifier
     */
    public String getChallengeId() {
        return challengeId;
    }
}
