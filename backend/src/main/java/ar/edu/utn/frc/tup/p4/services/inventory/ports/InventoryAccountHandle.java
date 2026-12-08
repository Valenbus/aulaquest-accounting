package ar.edu.utn.frc.tup.p4.services.inventory.ports;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Account handle that the inventory module reads, mirroring the published
 * subset of Persona 1's {@code StudentAccount}. Writable handles come from
 * {@link InventoryAccountPort#lockByKey}; the implementation is provided by
 * Persona 1 at integration, a test double stands in meanwhile.
 */
public interface InventoryAccountHandle {

    /** @return stable internal account primary key */
    UUID getAccountId();

    /** @return external student identifier */
    String getStudentId();

    /** @return external course cohort identifier */
    String getCourseCohortId();

    /** @return activity state; false does not prohibit reading */
    boolean isActive();

    /** @return lives the student has now, as Persona 1 stores them */
    int getCurrentLives();

    /** @return lives held by pending life holds, as Persona 1 stores them */
    int getReservedLives();

    /** @return total coins, as Persona 1 stores them; negative after a reversal */
    BigDecimal getTotalBalance();

    /** @return coins held by pending coin holds, as Persona 1 stores them */
    BigDecimal getReservedBalance();

    /**
     * Coins the student can still spend: the total minus the reserved ones.
     * Derived on the spot, never stored and not clamped: it can be zero or
     * negative.
     * @return {@code getTotalBalance() - getReservedBalance()}
     */
    default BigDecimal getAvailableBalance() {
        return getTotalBalance().subtract(getReservedBalance());
    }

    /**
     * Rejects an operation on an inactive account.
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException
     *         when the account is not active
     */
    void requireActive();
}
