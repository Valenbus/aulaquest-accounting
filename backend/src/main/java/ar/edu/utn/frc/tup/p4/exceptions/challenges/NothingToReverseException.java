package ar.edu.utn.frc.tup.p4.exceptions.challenges;

import java.util.UUID;

/**
 * The attempt moved no coins, no life and no item charge, so there is
 * nothing to give back. The orchestrator translates it to
 * NOTHING_TO_REVERSE.
 */
public final class NothingToReverseException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a nothing-to-reverse error.
     * @param account account of the attempt
     * @param challenge attempt identifier
     */
    public NothingToReverseException(UUID account, String challenge) {
        super("Attempt " + challenge + " has nothing to reverse in account " + account);
    }
}
