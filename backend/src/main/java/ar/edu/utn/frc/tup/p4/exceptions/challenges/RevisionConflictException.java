package ar.edu.utn.frc.tup.p4.exceptions.challenges;

import java.util.UUID;

/**
 * Motor sent the revision that was already applied, but with another total of
 * coins. The orchestrator translates it to REVISION_CONFLICT.
 */
public final class RevisionConflictException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a revision conflict error.
     * @param account account of the attempt
     * @param challenge attempt identifier
     * @param revision revision that came twice with different content
     */
    public RevisionConflictException(UUID account, String challenge, int revision) {
        super("Revision " + revision + " of attempt " + challenge + " in account " + account
                + " was already applied with another total of coins");
    }
}
