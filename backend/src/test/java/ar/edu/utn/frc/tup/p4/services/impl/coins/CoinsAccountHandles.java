package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;

/** Test bridge to the account behind a coins handle; used only through support.AccountState. */
public final class CoinsAccountHandles {

    private CoinsAccountHandles() {
    }

    /**
     * @param handle coins handle issued by the coins account port
     * @return the wrapped account handle
     * @throws IllegalArgumentException when the handle does not wrap an account handle
     */
    public static StudentAccount delegate(CoinsAccountHandle handle) {
        if (!(handle instanceof StudentAccountCoinsHandle coins)) {
            throw new IllegalArgumentException("Not a coins view of an account: " + handle);
        }
        return coins.delegate();
    }
}
