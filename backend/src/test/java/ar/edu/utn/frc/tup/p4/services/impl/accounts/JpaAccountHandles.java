package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;

/** Test bridge to the entity behind a locked handle; used only through support.AccountState. */
public final class JpaAccountHandles {

    private JpaAccountHandles() {
    }

    /**
     * @param handle locked handle issued by the account access
     * @return its entity, with the same writability check as the handle's own operations
     * @throws IllegalArgumentException when the handle is not a JPA handle
     * @throws IllegalStateException when the handle is not writable in this transaction
     */
    public static StudentAccountEntity writableEntity(StudentAccount handle) {
        if (!(handle instanceof JpaAccountHandle jpa)) {
            throw new IllegalArgumentException("Not a JPA account handle: " + handle);
        }
        return jpa.writableEntity();
    }
}
