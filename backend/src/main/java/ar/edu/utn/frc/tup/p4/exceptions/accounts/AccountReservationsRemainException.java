package ar.edu.utn.frc.tup.p4.exceptions.accounts;

/** Collaborator release returned while this account still has reserved resources. */
public final class AccountReservationsRemainException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public AccountReservationsRemainException() {
        super("Account reservations remain after collaborator release");
    }
}
