package ar.edu.utn.frc.tup.p4.services.accounts.ports;

import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;

/** Required by accounts; person 5 owns inventory transitions and the real implementation. */
public interface AccountInventoryPort {

    /**
     * Deactivates inventory and normalizes equipped/reserved items, preserving charges and consumed items.
     * Joins the existing transaction, locking account before items. Any failure rolls back the caller.
     * @param lockedAccount account locked by the deactivation flow
     */
    void deactivate(StudentAccount lockedAccount);

    /**
     * Reactivates eligible inventory without replenishing charges or resurrecting consumed items.
     * Joins the existing transaction, locking account before items. Any failure rolls back the caller.
     * @param lockedAccount account locked by the reactivation flow
     */
    void reactivate(StudentAccount lockedAccount);
}
