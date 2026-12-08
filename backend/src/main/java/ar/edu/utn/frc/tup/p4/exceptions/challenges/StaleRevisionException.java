package ar.edu.utn.frc.tup.p4.exceptions.challenges;

import java.util.UUID;

/**
 * Motor sent a revision lower than the last one applied to the attempt. The
 * orchestrator translates it to STALE_REVISION.
 */
public final class StaleRevisionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a stale revision error.
     * @param account account of the attempt
     * @param challenge attempt identifier
     * @param revision revision that came
     * @param latest last revision applied
     */
    public StaleRevisionException(UUID account, String challenge, int revision, int latest) {
        super("Revision " + revision + " of attempt " + challenge + " in account " + account
                + " is older than the applied revision " + latest);
    }
}
