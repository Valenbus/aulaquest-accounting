package ar.edu.utn.frc.tup.p4.exceptions.accounts;

/**
 * A deactivation or reactivation needs a resource port that has no implementation yet.
 * Account creation never needs one; the event is retried and ends in the DLT, never half-applied.
 */
public final class AccountResourceUnavailableException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public AccountResourceUnavailableException(Class<?> port) {
        super(port.getSimpleName() + " has no implementation yet; account deactivation and reactivation "
                + "are unavailable until its owner provides one");
    }
}
