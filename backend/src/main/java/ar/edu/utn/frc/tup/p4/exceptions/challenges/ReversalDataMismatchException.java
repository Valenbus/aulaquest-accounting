package ar.edu.utn.frc.tup.p4.exceptions.challenges;

import java.util.UUID;

/**
 * What a CHALLENGE_REVERSED says does not match what was settled for the
 * attempt. The orchestrator translates it to REVERSAL_DATA_MISMATCH. Carries
 * identifiers only.
 */
public final class ReversalDataMismatchException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Name of the field of the closure that does not match. */
    private final String what;

    /**
     * Creates a data-mismatch error.
     * @param account account of the attempt
     * @param challenge attempt identifier
     * @param failedCheck which part does not match (never a value)
     */
    public ReversalDataMismatchException(UUID account, String challenge, String failedCheck) {
        super("Reversal of attempt " + challenge + " in account " + account + " does not match: " + failedCheck);
        this.what = failedCheck;
    }

    /**
     * Returns which check failed, as the name of a field of the closure.
     * @return the field name, never a value
     */
    public String getWhat() {
        return what;
    }
}
