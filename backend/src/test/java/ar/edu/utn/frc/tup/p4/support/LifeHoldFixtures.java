package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;

import java.util.UUID;

/**
 * Reusable person 6 fixture: opens a real, persisted PENDING {@code LifeHoldEntity}
 * for integration tests that need one already reserved before exercising another
 * domain (challenge resolution, cancellation, account deactivation).
 * <p>Goes through the real {@link LifeHoldTransactionService#createLifeHold}, the
 * same entry point the challenge-reservation flow uses — never a raw {@code INSERT}
 * — so the fixture exercises the same invariants (one hold per challenge, reservedLives
 * kept in sync, account locked first) as production. Requires
 * {@code app.lifeholds.enabled=true} and {@code app.lives.writer.enabled=true} on the test, plus an
 * {@code InventoryItemService} bean, which the service needs wired: turn on
 * {@code app.inventory.writer.enabled=true} for the real one, or mock it if the test never
 * touches items. Also an already-open, writable
 * transaction (MANDATORY propagation, see {@link LifeHoldTransactionService}): call
 * this from inside the same {@code TransactionTemplate} block the test already opens
 * for its own setup, the same way {@link StudentAccountFixtures} works.
 */
public final class LifeHoldFixtures {

    private LifeHoldFixtures() {
    }

    /**
     * Opens a PENDING hold for {@code challengeId}, locking the
     * account by id first (see {@link LifeHoldTransactionService#createLifeHold}).
     * @param service real {@link LifeHoldTransactionService} bean, injected by the test
     * @param accounts real {@link AccountAccessService} bean, injected by the test
     * @param accountId account to reserve a life on, not yet locked by the caller
     * @param challengeId challenge the life is reserved for
     * @return the new PENDING hold
     */
    public static LifeHoldEntity openHold(LifeHoldTransactionService service, AccountAccessService accounts,
                                          UUID accountId, String challengeId) {
        return service.createLifeHold(accounts.lockById(accountId), challengeId);
    }
}
