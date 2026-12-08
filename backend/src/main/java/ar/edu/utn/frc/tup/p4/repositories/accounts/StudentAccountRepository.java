package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReconciliationSnapshot;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Account-owned persistence boundary. Intentionally has no delete or detached-entity merge operation. */
public interface StudentAccountRepository {
    /**
     * Reads by natural key without filtering activity.
     * @param key account identity
     * @return existing account, including inactive
     */
    Optional<StudentAccountEntity> findByKey(AccountKey key);

    /**
     * Reads by primary key without filtering activity.
     * @param id account primary key
     * @return existing account, including inactive
     */
    Optional<StudentAccountEntity> findById(UUID id);

    /**
     * Locks one account by its natural key.
     * @param key account identity
     * @return freshly locked account in the current writable transaction
     */
    Optional<StudentAccountEntity> lockByKey(AccountKey key);

    /**
     * Locks one account by its primary key.
     * @param id account primary key
     * @return freshly locked account in the current writable transaction
     */
    Optional<StudentAccountEntity> lockById(UUID id);

    /** @param account newly constructed transient state to insert, never merge */
    void insert(StudentAccountEntity account);

    /** Inserts and locks a new account so ledger collaborators can write against its real row. */
    void insertAndLock(StudentAccountEntity account);

    /**
     * Checks current persistence-context ownership and lock mode.
     * @param account candidate managed object
     * @return whether this transaction holds its write lock
     */
    boolean hasWriteLock(StudentAccountEntity account);

    /** @param account managed, locked object whose pending changes must be flushed, without commit */
    void flushLocked(StudentAccountEntity account);

    /**
     * Same as {@link #flushLocked} for several accounts, with one flush for all of them.
     * @param accounts managed objects, every one locked in this transaction
     * @throws IllegalStateException when any of them is not locked here; nothing is flushed
     */
    void flushAllLocked(List<StudentAccountEntity> accounts);

    /**
     * Reads only the scalar state needed by account queries.
     * @param key account identity
     * @return scalar state projection, including inactive accounts
     */
    Optional<AccountValues> findValues(AccountKey key);

    /**
     * Checks the last audited state before the first COURSE_ARCHIVED transition.
     * Missing audit history denies historical access.
     * @param accountId account whose archive provenance is checked
     * @return whether the student still had an active account when the cohort was archived
     */
    boolean wasActiveWhenArchived(UUID accountId);

    /**
     * Reads a bounded page of scalar ranking input, plus one lookahead row.
     * Offset pages can skip or repeat rows if enrollment or activity changes
     * between requests. Deep pages also scan and discard preceding rows.
     * @param cohortId external cohort identity
     * @param page zero-based page number
     * @param size requested page size
     * @return minimal ranking projections for active accounts only
     */
    List<AccountRankingValues> findRankingValues(String cohortId, int page, int size);

    /**
     * Reads a stable batch without filtering on mutable activity state.
     * @param cohortId cohort identity
     * @param afterId exclusive cursor, null for the first batch
     * @param limit maximum rows
     * @return ordered account identifiers
     */
    List<UUID> findAccountIds(String cohortId, UUID afterId, int limit);

    /**
     * Reads a stable batch across every cohort, without filtering on mutable activity state.
     * @param afterId exclusive cursor, null for the first batch
     * @param limit maximum rows
     * @return ordered account identifiers
     */
    List<UUID> findAllAccountIds(UUID afterId, int limit);

    /**
     * Reads the stored counters of a batch of accounts in one query, without locks.
     * @param ids accounts of the batch
     * @return one snapshot per existing account, in no particular order
     */
    List<AccountReconciliationSnapshot> findReconciliationSnapshots(Collection<UUID> ids);

    /** Includes active and previously unenrolled accounts that still need permanent archival. */
    boolean hasUnarchivedAccounts(String courseCohortId);
}
