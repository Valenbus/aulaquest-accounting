package ar.edu.utn.frc.tup.p4.services.impl.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import lombok.extern.slf4j.Slf4j;

/**
 * The check every transition that ends a PENDING life hold makes before the
 * account gives back or charges its reserved life (StudentAccount, #517): a
 * hold reserves exactly one life. Anything else is logged as critical and
 * stops the operation.
 */
@Slf4j
final class ReservedLives {

    /** Utility class, never instantiated. */
    private ReservedLives() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Requires the hold to reserve exactly one life.
     * @param account locked account that owns the hold
     * @param hold locked PENDING hold
     */
    static void requireSingleLife(StudentAccount account, LifeHoldEntity hold) {
        if (hold.getQuantity() != LifeHoldEntity.SINGLE_LIFE) {
            log.error("CRITICAL: life hold {} of account {} reserves {} lives, expected {}",
                    hold.getId(), account.getAccountId(), hold.getQuantity(), LifeHoldEntity.SINGLE_LIFE);
            throw new IllegalStateException("A life hold must reserve exactly one life");
        }
    }
}
