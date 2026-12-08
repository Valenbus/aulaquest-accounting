package ar.edu.utn.frc.tup.p4.repositories.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** JPA implementation restricted to the coin_holds table. */
@Repository
@RequiredArgsConstructor
public class JpaCoinHoldRepository implements CoinHoldRepository {
    /** Query parameter name of the owner account. */
    private static final String ACCOUNT = "account";
    /** Query parameter name of the PENDING status. */
    private static final String PENDING = "pending";
    /** Query parameter name of the order. */
    private static final String ORDER = "order";
    /** Query parameter name of the course. */
    private static final String COURSE = "course";
    /** Start of every query that reads whole holds. */
    private static final String SELECT_HOLDS = "select h from CoinHoldEntity h ";
    /** Transaction-scoped EntityManager proxy provided by Spring. */
    private final EntityManager entityManager;

    /** {@inheritDoc} */
    @Override
    public void insert(CoinHoldEntity hold) {
        requireWriteTransaction();
        entityManager.persist(hold);
    }

    /** {@inheritDoc} */
    @Override
    public Optional<CoinHoldEntity> findById(UUID id) {
        return Optional.ofNullable(entityManager.find(CoinHoldEntity.class, id));
    }

    /** {@inheritDoc} */
    @Override
    public Optional<CoinHoldEntity> lockById(UUID id) {
        requireWriteTransaction();
        return findById(id).map(this::lockFresh);
    }

    /** {@inheritDoc} */
    @Override
    public Optional<CoinHoldEntity> findByAccountAndOrder(UUID accountId, String orderId) {
        return entityManager.createQuery(SELECT_HOLDS
                        + "where h.accountId = :account and h.orderId = :order", CoinHoldEntity.class)
                .setParameter(ACCOUNT, accountId).setParameter(ORDER, orderId)
                // A list, not a stream: outside a transaction a lazy stream
                // would outlive its ResultSet.
                .getResultList().stream().findFirst();
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinHoldEntity> findPendingByCourseOrder(String courseId, String orderId) {
        return entityManager.createQuery(SELECT_HOLDS
                        + "where h.courseId = :course and h.orderId = :order and h.status = :pending "
                        + "order by h.accountId, h.id", CoinHoldEntity.class)
                .setParameter(COURSE, courseId).setParameter(ORDER, orderId)
                .setParameter(PENDING, HoldStatus.PENDING)
                .getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinHoldEntity> findCommittedByCourseOrder(String courseId, String orderId) {
        return entityManager.createQuery(SELECT_HOLDS
                        + "where h.courseId = :course and h.orderId = :order and h.status = :committed "
                        + "order by h.accountId, h.id", CoinHoldEntity.class)
                .setParameter(COURSE, courseId).setParameter(ORDER, orderId)
                .setParameter("committed", HoldStatus.COMMITTED)
                .getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinHoldEntity> findPendingByAccount(UUID accountId) {
        return entityManager.createQuery(SELECT_HOLDS
                        + "where h.accountId = :account and h.status = :pending "
                        + "order by h.expiresAt, h.id", CoinHoldEntity.class)
                .setParameter(ACCOUNT, accountId).setParameter(PENDING, HoldStatus.PENDING)
                .getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinHoldEntity> lockPendingByAccount(UUID accountId) {
        requireWriteTransaction();
        List<UUID> ids = entityManager.createQuery("select h.id from CoinHoldEntity h "
                        + "where h.accountId = :account and h.status = :pending order by h.id", UUID.class)
                .setParameter(ACCOUNT, accountId).setParameter(PENDING, HoldStatus.PENDING)
                .getResultList();
        // Locks one row at a time in id order, so concurrent callers
        // never cross their lock order. A hold resolved between the read
        // and its lock is dropped after the fresh reload.
        return ids.stream()
                .map(id -> entityManager.find(CoinHoldEntity.class, id))
                .filter(Objects::nonNull)
                .map(this::lockFresh)
                .filter(hold -> hold.getStatus() == HoldStatus.PENDING)
                .toList();
    }

    /** {@inheritDoc} */
    @Override
    public List<UUID> findPendingIdsByOrder(String orderId) {
        return entityManager.createQuery("select h.id from CoinHoldEntity h "
                        + "where h.orderId = :order and h.status = :pending order by h.id", UUID.class)
                .setParameter(ORDER, orderId).setParameter(PENDING, HoldStatus.PENDING)
                .getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public List<UUID> findExpiredPendingIds(Instant now, int limit) {
        Objects.requireNonNull(now, "now");
        if (limit <= 0) {
            throw new IllegalArgumentException("Batch limit must be greater than zero");
        }
        return entityManager.createQuery("select h.id from CoinHoldEntity h "
                        + "where h.status = :pending and h.expiresAt < :now "
                        + "order by h.expiresAt, h.id", UUID.class)
                .setParameter(PENDING, HoldStatus.PENDING).setParameter("now", now)
                .setMaxResults(limit)
                .getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public List<String> findOrganizationsWithAccounts() {
        return entityManager.createQuery("select distinct a.organizationId from StudentAccountEntity a "
                        + "order by a.organizationId", String.class)
                .getResultList();
    }

    private CoinHoldEntity lockFresh(CoinHoldEntity hold) {
        if (!hasWriteLock(hold)) {
            // Refresh keeps a prior unlocked read from leaving stale cached values.
            // Never refresh a second lock in the same transaction:
            // that would discard its own pending writes.
            entityManager.refresh(hold, LockModeType.PESSIMISTIC_WRITE);
        }
        return hold;
    }

    private boolean hasWriteLock(CoinHoldEntity hold) {
        LockModeType mode = entityManager.getLockMode(hold);
        return mode == LockModeType.PESSIMISTIC_WRITE || mode == LockModeType.PESSIMISTIC_FORCE_INCREMENT;
    }

    private void requireWriteTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("An existing writable transaction is required");
        }
    }
}
