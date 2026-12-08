package ar.edu.utn.frc.tup.p4.services.coins.ports;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Account access boundary used by coins services, mirroring Persona 1's
 * {@code AccountAccessService}. Implementations require an existing writable
 * transaction (MANDATORY) for lock and save operations and never open an
 * independent one. Locked handles last until the caller commits or rolls back.
 * Missing accounts throw the canonical AccountNotFoundException.
 */
public interface CoinsAccountPort {

    /**
     * Reads an account without a write lock.
     * @param accountId internal account identifier
     * @return existing account for reading
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException
     *         when missing
     */
    CoinsAccountHandle findById(UUID accountId);

    /**
     * Locks only the requested account in the caller's transaction.
     * @param accountId internal account identifier
     * @return account handle managed by this transaction
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException
     *         when missing
     */
    CoinsAccountHandle lockById(UUID accountId);

    /**
     * Persists changes to a handle locked in this transaction; no commit.
     * @param lockedAccount account previously obtained through lockById
     * @throws IllegalStateException when the handle is not locked here
     */
    void saveLocked(CoinsAccountHandle lockedAccount);

    /**
     * Same as {@link #saveLocked} for several handles, with one flush for all of them.
     * @param lockedAccounts accounts previously obtained through lockById
     * @throws IllegalStateException when any handle is not locked here
     */
    void saveAllLocked(List<CoinsAccountHandle> lockedAccounts);

    /**
     * Keyset batch of account ids, inactive included; no write locks.
     * @param courseCohortId external cohort identity
     * @param afterAccountId exclusive cursor, null for the first batch
     * @param limit batch size from 1 to 500
     * @return identifiers ordered by the database UUID order
     */
    List<UUID> findAccountIdsByCohort(String courseCohortId, UUID afterAccountId, int limit);

    /**
     * Keyset batch of every account id of every cohort, inactive included; no
     * write locks. Only for background passes that visit each account on its
     * own, never to add up amounts of different cohorts.
     * @param afterAccountId exclusive cursor, null for the first batch
     * @param limit batch size from 1 to 500
     * @return identifiers ordered by the database UUID order
     */
    List<UUID> findAccountIds(UUID afterAccountId, int limit);

    /**
     * Stored balances of a batch of accounts, in one read and without locks,
     * for a batch reconciliation (#528). An account that is not visible is
     * left out of the result instead of throwing.
     * @param accountIds from 1 to 500 accounts
     * @return one snapshot per visible account, in no particular order
     */
    List<CoinsBalanceSnapshot> findBalanceSnapshots(List<UUID> accountIds);

    /**
     * Resolves the account of one student in one cohort for reading, including
     * inactive accounts. Absence is normal for history queries and never throws.
     * @param studentId exact external student identifier
     * @param courseCohortId exact external cohort identifier
     * @return the account identifier, or empty when the pair has no account
     */
    Optional<UUID> findAccountIdByKey(String studentId, String courseCohortId);
}
