package ar.edu.utn.frc.tup.p4.exceptions.accounts;

/** A definitively archived account cannot be reactivated. */
public final class AccountArchivedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public AccountArchivedException() {
        super("Archived accounts cannot be reactivated");
    }
}
