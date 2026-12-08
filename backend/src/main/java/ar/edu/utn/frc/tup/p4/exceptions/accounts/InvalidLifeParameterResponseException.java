package ar.edu.utn.frc.tup.p4.exceptions.accounts;

/**
 * Courses (or, with the old path on, Backoffice) answered the PAR-12 GET, but the body is not a
 * usable PAR-12 snapshot (not JSON, another parameter key or cohort, or invalid values).
 * Retrying the same GET would read the same answer.
 */
public final class InvalidLifeParameterResponseException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Version read from the answer, raw, for the audit line; null when it could not be read. */
    private final transient Object responseVersion;

    /**
     * Builds the rejection.
     * @param message what is wrong with the answer, without its content
     * @param answerVersion version read from the answer, or null
     * @param cause the parsing or validation failure
     */
    public InvalidLifeParameterResponseException(String message, Object answerVersion, Throwable cause) {
        super(message, cause);
        this.responseVersion = answerVersion;
    }

    /**
     * Version read from the answer.
     * @return the raw version, or null when it could not be read
     */
    public Object version() {
        return responseVersion;
    }

    /**
     * Short reason for audit lines and metrics: the type of the underlying failure.
     * @return simple name of the cause, or of this exception when there is none
     */
    public String reason() {
        Throwable cause = getCause();
        return (cause == null ? this : cause).getClass().getSimpleName();
    }
}
