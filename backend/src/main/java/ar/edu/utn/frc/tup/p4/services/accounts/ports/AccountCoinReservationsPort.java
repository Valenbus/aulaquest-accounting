package ar.edu.utn.frc.tup.p4.services.accounts.ports;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;

/** Required by accounts; person 4 owns the implementation and all coin-hold rules. */
public interface AccountCoinReservationsPort {

    /**
     * Releases every PENDING coin hold with ACCOUNT_DEACTIVATED in the caller's transaction.
     * Updates holds, reservedBalance and common outbox atomically; failure propagates for rollback.
     * Account locking precedes hold locking; completion leaves no pending holds or reserved coins.
     * @param lockedAccount account locked in the existing deactivation transaction
     * @param context why the account is deactivated and who asked for it, for the audit line
     */
    void releaseForDeactivation(StudentAccount lockedAccount, AccountDeactivationContext context);
}
