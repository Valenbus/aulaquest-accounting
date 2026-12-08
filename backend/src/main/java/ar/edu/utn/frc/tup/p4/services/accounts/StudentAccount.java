package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Canonical account handle owned by person 1, not a JPA entity or an HTTP response.
 * The JPA adapter supplies read-only or transaction-bound writable handles in delivery B.
 * Mutators require this account's pessimistic lock in the caller's active transaction.
 * Other modules own ledger/hold rules and must update their data atomically with these fields.
 * Read handles must never be mutated or later saved as detached snapshots.
 */
public interface StudentAccount {

    /** @return stable internal primary key, preserved across re-enrollment */
    UUID getAccountId();

    /** @return immutable student/cohort identity */
    AccountKey getKey();

    /** @return organization that owns the account, never changes */
    String getOrganizationId();

    /** @return external enrollment identifier */
    String getEnrollmentId();

    /** @return activity state; false does not prohibit reading */
    boolean isActive();

    /** @return logical deletion reason, or null while active */
    AccountDeletionReason getDeletionReason();

    /** @return logical deletion time, or null while active */
    Instant getDeletedDatetime();

    /** @return exact total balance, including valid negative balances */
    BigDecimal getTotalBalance();

    /** @return reserved coins */
    BigDecimal getReservedBalance();

    /** @return current lives */
    int getCurrentLives();

    /** @return reserved lives */
    int getReservedLives();

    /** @return total historical lost lives */
    int getTotalLivesLost();

    /**
     * Requires an active account, under the caller's lock for write operations.
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException if inactive
     */
    void requireActive();

    /**
     * Moves totalBalance by a signed amount. A debit never leaves it below reservedBalance while
     * coins are reserved; a credit always passes.
     * @param delta signed amount, positive for a credit
     * @return resulting totalBalance
     */
    BigDecimal moveBalance(BigDecimal delta);

    /**
     * Whether a resulting balance would leave the reserved coins uncovered (holds PENDING).
     * @param resultingBalance totalBalance the operation would leave
     * @return true if coins are reserved and the balance would not cover them
     */
    boolean wouldUncoverReservedBalance(BigDecimal resultingBalance);

    /**
     * Moves coins from available to reserved for a created or increased hold.
     * @param amount positive amount, already checked against the available balance
     */
    void reserveBalance(BigDecimal amount);

    /**
     * Returns the coins of a hold released without a charge.
     * @param amount positive amount of the hold
     */
    void releaseReservedBalance(BigDecimal amount);

    /**
     * Charges a confirmed hold: reserved and total go down together.
     * @param amount positive amount of the hold
     * @return resulting totalBalance
     */
    BigDecimal chargeReservedBalance(BigDecimal amount);

    /**
     * Credits lives truncated at the maximum.
     * @param requested nonnegative lives asked for
     * @param maxLives current PAR-12 maximum of the cohort
     * @return lives actually credited; may be 0
     */
    int creditLives(int requested, int maxLives);

    /**
     * Takes lives that are not reserved.
     * @param quantity nonnegative lives to take
     */
    void debitLives(int quantity);

    /**
     * Whether taking lives would leave the reserved ones uncovered.
     * @param quantity nonnegative lives to take
     * @return true if the debit is not possible
     */
    boolean wouldUncoverReservedLives(int quantity);

    /** Reserves one available life for a challenge attempt. */
    void reserveLife();

    /** Returns the life of a hold released without losing it. */
    void releaseReservedLife();

    /** Takes the reserved life of a failed attempt and counts the loss. */
    void chargeReservedLife();

    /** Counts a lost life whose entry was written outside a hold. */
    void countLifeLost();

    /** Gives back one counted loss (reversal or rectification of a lost life). */
    void restoreLifeLost();






    /** Marks the account inactive after all collaborator releases have completed. */
    void deactivate(AccountDeletionReason reason, Instant deletedAt);

    /** Restores an unenrolled account after the current enrollment was verified. */
    void reactivate(String enrollmentId);
}
