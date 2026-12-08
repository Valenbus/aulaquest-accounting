package ar.edu.utn.frc.tup.p4.services.coins.ports;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Locked account handle that the coins module reads and updates, mirroring the
 * published subset of Persona 1's {@code StudentAccount}. Writable handle
 * obtained through {@link CoinsAccountPort#lockById}; set operations require
 * the pessimistic lock taken in this same transaction. The implementation
 * wraps Persona 1's StudentAccount (see AccountAccessCoinsAccountAdapter).
 */
public interface CoinsAccountHandle {

    /**
     * @return stable internal account primary key
     */
    UUID getAccountId();

    /**
     * @return external student identifier
     */
    String getStudentId();

    /**
     * @return external course cohort identifier
     */
    String getCourseCohortId();

    /**
     * @return activity state; false does not prohibit reading
     */
    boolean isActive();

    /**
     * @return exact total balance, including valid negative balances
     */
    BigDecimal getTotalBalance();

    /**
     * Read-only: the coins module never writes reserves.
     * @return balance held by PENDING coin holds, owned by Persona 4
     */
    BigDecimal getReservedBalance();

    /**
     * Moves the total coins balance by a signed amount, only from
     * LedgerWriteService.post with its entry. A debit never leaves the
     * total below the reserved coins; a credit always passes.
     * @param delta signed amount, positive for a credit
     * @return resulting totalBalance
     */
    BigDecimal moveBalance(BigDecimal delta);

    /**
     * Whether a resulting balance would leave the coins of PENDING holds uncovered.
     * @param resultingBalance totalBalance the operation would leave
     * @return true if coins are reserved and the balance would not cover them
     */
    boolean wouldUncoverReservedBalance(BigDecimal resultingBalance);


    /**
     * Rejects an operation on an inactive account.
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException
     *         when the account is not active
     */
    void requireActive();
}
