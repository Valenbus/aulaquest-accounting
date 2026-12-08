package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountReservationsRemainException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationResources;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountCoinReservationsPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountInventoryPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountLifeReservationsPort;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Coordinates only; each resource owner performs its own durable changes in this transaction.
 * Ports are resolved on use (see AccountResourcePorts): a missing one fails before any change.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "lifecycle-enabled", havingValue = "true")
public class AccountDeactivationResourcesImpl implements AccountDeactivationResources {
    private final ObjectProvider<AccountCoinReservationsPort> coins;
    private final ObjectProvider<AccountLifeReservationsPort> lives;
    private final ObjectProvider<AccountInventoryPort> inventory;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void release(StudentAccount account, AccountDeactivationContext context) {
        AccountCoinReservationsPort coinReservations =
                AccountResourcePorts.require(coins, AccountCoinReservationsPort.class);
        AccountLifeReservationsPort lifeReservations =
                AccountResourcePorts.require(lives, AccountLifeReservationsPort.class);
        AccountInventoryPort accountInventory = AccountResourcePorts.require(inventory, AccountInventoryPort.class);
        coinReservations.releaseForDeactivation(account, context);
        lifeReservations.releaseForDeactivation(account, context);
        accountInventory.deactivate(account);
        if (account.getReservedBalance().signum() != 0 || account.getReservedLives() != 0) {
            throw new AccountReservationsRemainException();
        }
    }
}
