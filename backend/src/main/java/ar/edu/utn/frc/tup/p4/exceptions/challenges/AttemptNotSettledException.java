package ar.edu.utn.frc.tup.p4.exceptions.challenges;

import java.util.UUID;

/**
 * The attempt has no settlement to reverse in this account: it was never
 * closed, or it was aborted. The orchestrator translates it to
 * ATTEMPT_NOT_SETTLED.
 */
public final class AttemptNotSettledException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a not-settled error.
     * @param account account of the attempt
     * @param challenge attempt identifier
     */
    public AttemptNotSettledException(UUID account, String challenge) {
        super("Attempt " + challenge + " has no settlement in account " + account);
    }
}
