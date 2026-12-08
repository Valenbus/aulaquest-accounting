package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountInventoryPort;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAccountLifecycleService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Inventory side of the account lifecycle: what Persona 1 calls, in its own
 * transaction, when an account is deactivated or reactivated. It only hands
 * the account identifier to the inventory lifecycle service. It never touches
 * the account handle, so it changes nothing in the account, and it lets every
 * failure through: the caller rolls back the whole transaction, and that
 * includes the items. It exists exactly when the accounts module needs it.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "lifecycle-enabled", havingValue = "true")
public class AccountInventoryLifecycleAdapter implements AccountInventoryPort {

    /** Account-wide inventory changes; needs only the inventory repository. */
    private final InventoryAccountLifecycleService lifecycle;

    /**
     * {@inheritDoc}
     */
    @Override
    public void deactivate(StudentAccount lockedAccount) {
        lifecycle.deactivateInventoryForAccount(requireAccount(lockedAccount).getAccountId());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void reactivate(StudentAccount lockedAccount) {
        lifecycle.reactivateInventoryForAccount(requireAccount(lockedAccount).getAccountId());
    }

    private static StudentAccount requireAccount(StudentAccount account) {
        if (account == null) {
            throw new IllegalArgumentException("account is required");
        }
        return account;
    }
}
