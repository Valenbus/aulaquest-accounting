package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

/**
 * Inventory's view of accounts, over Persona 1's real account access facade.
 * Always registered: the account access facade itself carries no flag, and
 * inventory's own writer/query flags only gate the services that use this port,
 * not this port itself. Every handle it returns only reads {@code StudentAccount};
 * it never writes to it, so it fits both the read-only and the lock methods below.
 */
@Component
@RequiredArgsConstructor
public class InventoryAccountAdapter implements InventoryAccountPort {

    /** Persona 1's account facade; already enforces its own transaction rules. */
    private final AccountAccessService accountAccess;

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<InventoryAccountHandle> findOptionalByKey(String studentId, String courseCohortId) {
        return accountAccess.findOptionalByKey(new AccountKey(studentId, courseCohortId)).map(this::toHandle);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public InventoryAccountHandle lockByKey(String studentId, String courseCohortId) {
        return toHandle(accountAccess.lockByKey(new AccountKey(studentId, courseCohortId)));
    }

    // #590: findOptionalById returns empty without throwing. Catching the
    // AccountNotFoundException of findById, as before, left the caller's
    // transaction rollback-only, so a later commit failed.
    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<InventoryAccountHandle> findByAccountId(UUID accountId) {
        return accountAccess.findOptionalById(accountId).map(this::toHandle);
    }

    private InventoryAccountHandle toHandle(StudentAccount account) {
        return new Handle(account);
    }

    /** Read-only view of a {@code StudentAccount}; never mutates it. */
    private static final class Handle implements InventoryAccountHandle {
        /** Wrapped account; only ever read. */
        private final StudentAccount account;

        private Handle(StudentAccount wrapped) {
            this.account = wrapped;
        }

        @Override
        public UUID getAccountId() {
            return account.getAccountId();
        }

        @Override
        public String getStudentId() {
            return account.getKey().studentId();
        }

        @Override
        public String getCourseCohortId() {
            return account.getKey().courseCohortId();
        }

        @Override
        public boolean isActive() {
            return account.isActive();
        }

        @Override
        public int getCurrentLives() {
            return account.getCurrentLives();
        }

        @Override
        public int getReservedLives() {
            return account.getReservedLives();
        }

        @Override
        public BigDecimal getTotalBalance() {
            return account.getTotalBalance();
        }

        @Override
        public BigDecimal getReservedBalance() {
            return account.getReservedBalance();
        }

        @Override
        public void requireActive() {
            account.requireActive();
        }
    }
}
