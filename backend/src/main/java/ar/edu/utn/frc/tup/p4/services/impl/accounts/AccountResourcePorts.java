package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountResourceUnavailableException;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Holds, life holds and inventory ports are owned by persons 4, 6 and 5 and may not exist yet.
 * They are injected lazily so account creation, which never uses them, works without them.
 */
final class AccountResourcePorts {

    private AccountResourcePorts() {
    }

    /** Returns the implementation, or fails loudly when the owner has not provided one. */
    static <T> T require(ObjectProvider<T> provider, Class<T> port) {
        T implementation = provider.getIfAvailable();
        if (implementation == null) {
            throw new AccountResourceUnavailableException(port);
        }
        return implementation;
    }
}
