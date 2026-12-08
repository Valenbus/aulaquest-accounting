package ar.edu.utn.frc.tup.p4.exceptions.accounts;

/** No coherent effective PAR-12 configuration is available; never substitute invented lives. */
public final class LifeParametersUnavailableException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Creates the domain error for absent or unusable effective configuration. */
    public LifeParametersUnavailableException() {
        super("Effective PAR-12 parameters are unavailable");
    }

    /** Preserves the invalid persisted configuration that caused this domain error. */
    public LifeParametersUnavailableException(Throwable cause) {
        super("Effective PAR-12 parameters are unavailable", cause);
    }

}
