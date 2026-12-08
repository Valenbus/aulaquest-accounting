package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReconciliationSnapshot;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.repositories.PageOffset;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * JPA implementation for student_accounts and its audit mirror. Inside an
 * organization scope every lookup only sees accounts of that organization: an
 * account of another one is read exactly as a missing one.
 */
@Repository
@RequiredArgsConstructor
public class JpaStudentAccountRepository implements StudentAccountRepository {
    private static final String COHORT_PARAMETER = "cohort";
    private static final String ORGANIZATION_PARAMETER = "organization";
    /** Predicate of the current organization, appended when a scope is open. */
    private static final String IN_ORGANIZATION = " and a.organizationId = :" + ORGANIZATION_PARAMETER;

    /** Transaction-scoped EntityManager proxy provided by Spring. */
    private final EntityManager entityManager;

    /** Warns about reads that see every organization (#590). */
    private final UnscopedAccountReads unscopedReads = new UnscopedAccountReads();

    /** {@inheritDoc} */
    @Override
    public Optional<StudentAccountEntity> findByKey(AccountKey key) {
        unscopedReads.filteredByOrganization("findByKey");
        TypedQuery<StudentAccountEntity> query = entityManager.createQuery("select a from StudentAccountEntity a "
                        + "where a.studentId = :student and a.courseCohortId = :cohort" + organizationPredicate(),
                        StudentAccountEntity.class)
                .setParameter("student", key.studentId()).setParameter(COHORT_PARAMETER, key.courseCohortId());
        return inOrganization(query).getResultStream().findFirst();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<StudentAccountEntity> findById(UUID id) {
        unscopedReads.filteredByOrganization("findById");
        return Optional.ofNullable(entityManager.find(StudentAccountEntity.class, id)).filter(this::visible);
    }

    /** {@inheritDoc} */
    @Override
    public Optional<StudentAccountEntity> lockByKey(AccountKey key) {
        requireWriteTransaction();
        return findByKey(key).map(this::lockFresh);
    }

    /** {@inheritDoc} */
    @Override
    public Optional<StudentAccountEntity> lockById(UUID id) {
        requireWriteTransaction();
        return findById(id).map(this::lockFresh);
    }

    /** {@inheritDoc} */
    @Override
    public void insert(StudentAccountEntity account) {
        requireWriteTransaction();
        entityManager.persist(account);
    }

    /** {@inheritDoc} */
    @Override
    public void insertAndLock(StudentAccountEntity account) {
        insert(account);
        entityManager.flush();
        entityManager.lock(account, LockModeType.PESSIMISTIC_WRITE);
    }

    /** {@inheritDoc} */
    @Override
    public boolean hasWriteLock(StudentAccountEntity account) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly() || !entityManager.contains(account)) {
            return false;
        }
        LockModeType mode = entityManager.getLockMode(account);
        return mode == LockModeType.PESSIMISTIC_WRITE || mode == LockModeType.PESSIMISTIC_FORCE_INCREMENT;
    }

    /** {@inheritDoc} */
    @Override
    public void flushLocked(StudentAccountEntity account) {
        if (!hasWriteLock(account)) {
            throw new IllegalStateException("Account is not write-locked in the current transaction");
        }
        entityManager.flush();
    }

    /** {@inheritDoc} */
    @Override
    public void flushAllLocked(List<StudentAccountEntity> accounts) {
        if (accounts.isEmpty()) {
            return;
        }
        // Every handle is checked before the flush: an unlocked one writes nothing.
        for (StudentAccountEntity account : accounts) {
            if (!hasWriteLock(account)) {
                throw new IllegalStateException("Account " + account.getId()
                        + " is not write-locked in the current transaction");
            }
        }
        entityManager.flush();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<AccountValues> findValues(AccountKey key) {
        unscopedReads.filteredByOrganization("findValues");
        TypedQuery<AccountValues> query = entityManager.createQuery("select new ar.edu.utn.frc.tup.p4.repositories.accounts.AccountValues("
                        + "a.totalBalance, a.reservedBalance, a.currentLives, a.reservedLives, a.totalLivesLost, a.active) "
                        + "from StudentAccountEntity a where a.studentId = :student and a.courseCohortId = :cohort"
                        + organizationPredicate(), AccountValues.class)
                .setParameter("student", key.studentId()).setParameter(COHORT_PARAMETER, key.courseCohortId());
        return inOrganization(query).getResultStream().findFirst();
    }

    /** {@inheritDoc} */
    @Override
    public boolean wasActiveWhenArchived(UUID accountId) {
        String sql = "select case when a.is_active = 1 then 1 else 0 end "
                + "from student_accounts_audit a "
                + "where a.id = :accountId and a.version < ("
                + "select min(archived.version) from student_accounts_audit archived "
                + "where archived.id = :accountId and archived.deletion_reason = 'COURSE_ARCHIVED') "
                + "order by a.version desc limit 1";
        List<?> snapshots = entityManager.createNativeQuery(sql)
                .setParameter("accountId", accountId.toString())
                .getResultList();
        return !snapshots.isEmpty() && ((Number) snapshots.get(0)).intValue() == 1;
    }

    /** {@inheritDoc} */
    @Override
    public List<AccountRankingValues> findRankingValues(String cohortId, int page, int size) {
        unscopedReads.filteredByOrganization("findRankingValues");
        TypedQuery<AccountRankingValues> query = entityManager.createQuery(
                "select new ar.edu.utn.frc.tup.p4.repositories.accounts.AccountRankingValues("
                        + "a.studentId, a.totalLivesLost) from StudentAccountEntity a "
                        + "where a.courseCohortId = :cohort and a.active = true" + organizationPredicate()
                        + " order by a.id", AccountRankingValues.class)
                .setParameter(COHORT_PARAMETER, cohortId);
        OptionalInt offset = PageOffset.of(page, size);
        if (offset.isEmpty()) {
            return List.of();
        }
        return inOrganization(query).setFirstResult(offset.getAsInt()).setMaxResults(size + 1).getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public List<UUID> findAccountIds(String cohortId, UUID afterId, int limit) {
        unscopedReads.filteredByOrganization("findAccountIds");
        String query = "select a.id from StudentAccountEntity a where a.courseCohortId = :cohort"
                + organizationPredicate();
        if (afterId != null) {
            query += " and a.id > :after";
        }
        TypedQuery<UUID> batch = inOrganization(entityManager.createQuery(query + " order by a.id", UUID.class)
                .setParameter(COHORT_PARAMETER, cohortId)).setMaxResults(limit);
        if (afterId != null) {
            batch.setParameter("after", afterId);
        }
        return batch.getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public List<AccountReconciliationSnapshot> findReconciliationSnapshots(Collection<UUID> ids) {
        unscopedReads.filteredByOrganization("findReconciliationSnapshots");
        if (ids.isEmpty()) {
            return List.of();
        }
        return inOrganization(entityManager.createQuery("select new ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReconciliationSnapshot("
                        + "a.id, a.studentId, a.courseCohortId, a.totalBalance, a.currentLives, a.totalLivesLost) "
                        + "from StudentAccountEntity a where a.id in :ids" + organizationPredicate(),
                        AccountReconciliationSnapshot.class)
                .setParameter("ids", ids)).getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public List<UUID> findAllAccountIds(UUID afterId, int limit) {
        unscopedReads.filteredByOrganization("findAllAccountIds");
        // Every organization only as global work (#590): inside one, only its accounts.
        String query = "select a.id from StudentAccountEntity a where a.id is not null" + organizationPredicate();
        if (afterId != null) {
            query += " and a.id > :after";
        }
        TypedQuery<UUID> batch = inOrganization(entityManager.createQuery(query + " order by a.id", UUID.class))
                .setMaxResults(limit);
        if (afterId != null) {
            batch.setParameter("after", afterId);
        }
        return batch.getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public boolean hasUnarchivedAccounts(String courseCohortId) {
        unscopedReads.filteredByOrganization("hasUnarchivedAccounts");
        TypedQuery<UUID> query = entityManager.createQuery("select a.id from StudentAccountEntity a "
                        + "where a.courseCohortId = :cohort and "
                        + "(a.active = true or a.deletionReason is null or a.deletionReason <> :archived)"
                        + organizationPredicate(), UUID.class)
                .setParameter(COHORT_PARAMETER, courseCohortId)
                .setParameter("archived", AccountDeletionReason.COURSE_ARCHIVED);
        return !inOrganization(query).setMaxResults(1).getResultList().isEmpty();
    }

    // Filtering in the predicate, before paging and counting: never page first and drop rows after.
    private static String organizationPredicate() {
        return OrganizationContext.current().isPresent() ? IN_ORGANIZATION : "";
    }

    private static <T> TypedQuery<T> inOrganization(TypedQuery<T> query) {
        OrganizationContext.current().ifPresent(organization -> query.setParameter(ORGANIZATION_PARAMETER, organization));
        return query;
    }

    // A lookup by primary key cannot filter in the query: an account of another organization is not visible.
    private boolean visible(StudentAccountEntity account) {
        return OrganizationContext.current().map(account.getOrganizationId()::equals).orElse(true);
    }

    private StudentAccountEntity lockFresh(StudentAccountEntity account) {
        if (!hasWriteLock(account)) {
            // Refresh prevents a prior unlocked read from leaving stale first-level-cache values.
            // Do not refresh a second lock in the same transaction: that would discard its own writes.
            entityManager.refresh(account, LockModeType.PESSIMISTIC_WRITE);
        }
        return account;
    }

    private void requireWriteTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("An existing writable transaction is required");
        }
    }
}
