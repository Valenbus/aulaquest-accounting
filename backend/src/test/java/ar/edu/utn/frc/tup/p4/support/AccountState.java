package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.JpaAccountHandles;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsAccountHandles;

/**
 * Sets the initial state of an account in a test. The handles have no setters
 * since #517: production code moves balances and lives only with the domain
 * operations, and DomainBoundariesArchTest keeps the entity setters out of
 * src/main. A test may still need a state no single operation leaves (a
 * negative balance, lives already lost), so it writes the locked entity:
 * {@code entityOf(account).setTotalBalance(...)}.
 */
public final class AccountState {

    private AccountState() {
    }

    /**
     * @param handle locked handle, in the transaction that locked it
     * @return the entity behind it
     * @throws IllegalStateException when the handle is not writable in this transaction
     */
    public static StudentAccountEntity entityOf(StudentAccount handle) {
        return JpaAccountHandles.writableEntity(handle);
    }

    /**
     * @param handle locked coins handle, in the transaction that locked it
     * @return the entity behind it
     * @throws IllegalStateException when the handle is not writable in this transaction
     */
    public static StudentAccountEntity entityOf(CoinsAccountHandle handle) {
        return entityOf(CoinsAccountHandles.delegate(handle));
    }
}
