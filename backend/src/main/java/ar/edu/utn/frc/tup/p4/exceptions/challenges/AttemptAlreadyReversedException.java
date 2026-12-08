package ar.edu.utn.frc.tup.p4.exceptions.challenges;

import java.util.UUID;

/**
 * The attempt was already reversed in this account. The orchestrator
 * translates it to ATTEMPT_ALREADY_REVERSED.
 */
public final class AttemptAlreadyReversedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates an already-reversed error.
     * @param account account of the attempt
     * @param challenge attempt identifier
     */
    public AttemptAlreadyReversedException(UUID account, String challenge) {
        super("Attempt " + challenge + " already reversed in account " + account);
    }
}
