package ar.edu.utn.frc.tup.p4.exceptions.accounts;

/** A Courses event conflicts with this account's currently recorded enrollment. */
public final class AccountEnrollmentConflictException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public AccountEnrollmentConflictException() {
        super("Enrollment does not match the account's current enrollment");
    }
}
