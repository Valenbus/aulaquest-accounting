package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReconciliationSnapshot;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Account access implemented only by person 1. All lookups include inactive accounts.
 * Missing accounts throw the canonical AccountNotFoundException; null input is invalid.
 * Lock/save implementations must require an existing, writable transaction (MANDATORY),
 * never start an independent transaction. Locks last until the caller commits or rolls back.
 * The JPA adapter enforces these rules using the caller's transaction and managed account handle.
 */
public interface AccountAccessService {

    /** Reads a possible account, including inactive state, without using absence as an exception. */
    Optional<StudentAccount> findOptionalByKey(AccountKey key);

    /**
     * Reads an account without a write lock.
     * @param key student/cohort pair
     * @return existing account for reading
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException when missing
     */
    StudentAccount findByKey(AccountKey key);

    /**
     * Reads an account without a write lock.
     * @param accountId internal account identifier
     * @return existing account for reading
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException when missing
     */
    StudentAccount findById(UUID accountId);

    /**
     * Reads a possible account by id, including inactive state, without
     * throwing: a miss never marks the caller's transaction rollback-only.
     * @param accountId internal account identifier
     * @return the account for reading, or empty when missing
     */
    Optional<StudentAccount> findOptionalById(UUID accountId);

    /**
     * Whether an account exists for the current work: one of another organization does not.
     * @param accountId internal account identifier
     * @return true when the account can be read here
     */
    boolean isVisible(UUID accountId);

    /**
     * Locks only the requested account in the caller's transaction.
     * @param key student/cohort pair
     * @return account handle managed by this transaction
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException when missing
     */
    StudentAccount lockByKey(AccountKey key);

    /**
     * Locks only the requested account in the caller's transaction.
     * @param accountId internal account identifier
     * @return account handle managed by this transaction
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException when missing
     */
    StudentAccount lockById(UUID accountId);

    /** Inserts a zero-state account and returns a locked handle in the caller's transaction. */
    StudentAccount create(AccountKey key, String enrollmentId, String createdUser);

    /**
     * Persists changes to a handle locked in this same transaction, without committing.
     * Implementations reject foreign/detached/unlocked handles; never merge stale snapshots.
     * @param lockedAccount account previously obtained through lockByKey or lockById
     * @throws IllegalStateException when the handle is not locked/managed in this transaction
     */
    void saveLocked(StudentAccount lockedAccount);

    /**
     * Same as {@link #saveLocked} for several handles, with one flush for all of them: a
     * flush walks the whole persistence context, so one per account grows with the batch.
     * @param lockedAccounts accounts previously obtained through lockByKey or lockById
     * @throws IllegalStateException when any handle is not locked/managed in this transaction
     */
    void saveAllLocked(List<? extends StudentAccount> lockedAccounts);

    /**
     * Reads a stable keyset batch, including active and inactive accounts, without write locks.
     * @param courseCohortId external cohort identity
     * @param afterAccountId exclusive cursor from the last batch, null for the first batch
     * @param limit batch size from 1 to 500
     * @return account identifiers ordered by the database UUID order
     */
    List<UUID> findAccountIdsByCohort(String courseCohortId, UUID afterAccountId, int limit);

    /**
     * Reads a stable keyset batch across every cohort, including active and inactive accounts,
     * without write locks. For background processes that visit each account on its own; never
     * to add up amounts of different cohorts.
     * @param afterAccountId exclusive cursor from the last batch, null for the first batch
     * @param limit batch size from 1 to 500
     * @return account identifiers ordered by the database UUID order
     */
    List<UUID> findAccountIds(UUID afterAccountId, int limit);

    /**
     * Reads the stored counters of a batch of accounts in one query, without write locks.
     * For reconciliations only: a snapshot is not a lock, so a mismatch has to be confirmed
     * under lock (lockById) before it is reported.
     * @param accountIds accounts of the batch, from 1 to 500
     * @return one snapshot per existing account, in no particular order
     */
    List<AccountReconciliationSnapshot> findReconciliationSnapshots(List<UUID> accountIds);
}
