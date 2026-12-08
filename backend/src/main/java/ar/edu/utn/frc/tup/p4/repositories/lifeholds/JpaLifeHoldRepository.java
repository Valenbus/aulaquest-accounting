package ar.edu.utn.frc.tup.p4.repositories.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.repositories.PersistenceFailures;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** JPA implementation of the life_holds persistence boundary. */
@Repository
@RequiredArgsConstructor
public class JpaLifeHoldRepository implements LifeHoldRepository {

    /** JPQL selecting the hold of an account for a challenge. */
    private static final String BY_ACCOUNT_AND_CHALLENGE = "select h from LifeHoldEntity h "
            + "where h.accountId = :account and h.challengeId = :challenge";
    /** Parameter name of the owner account. */
    private static final String ACCOUNT = "account";
    /** Parameter name of the challenge. */
    private static final String CHALLENGE = "challenge";
    /** Parameter name of the status filter. */
    private static final String STATUS = "status";

    /** Transaction-scoped EntityManager proxy provided by Spring. */
    private final EntityManager entityManager;

    /** {@inheritDoc} */
    @Override
    public void insert(LifeHoldEntity hold) {
        requireWriteTransaction();
        try {
            entityManager.persist(hold);
            // Flushed eagerly so a UNIQUE or FK violation surfaces inside the
            // caller transaction, not at an unrelated later flush.
            entityManager.flush();
        } catch (PersistenceException failure) {
            // Only a real constraint; a lock timeout or deadlock stays contention (#516).
            throw PersistenceFailures.translate(failure, "Life hold violates a database constraint");
        }
    }

    /** {@inheritDoc} */
    @Override
    public Optional<LifeHoldEntity> findById(UUID lifeHoldId) {
        return Optional.ofNullable(entityManager.find(LifeHoldEntity.class, lifeHoldId));
    }

    /** {@inheritDoc} */
    @Override
    public Optional<LifeHoldEntity> findByAccountAndChallenge(UUID accountId, String challengeId) {
        return entityManager.createQuery(BY_ACCOUNT_AND_CHALLENGE, LifeHoldEntity.class)
                .setParameter(ACCOUNT, accountId)
                .setParameter(CHALLENGE, challengeId)
                .getResultList().stream().findFirst();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<LifeHoldEntity> lockById(UUID lifeHoldId) {
        requireWriteTransaction();
        return Optional.ofNullable(entityManager.find(LifeHoldEntity.class, lifeHoldId))
                .map(this::lockFresh);
    }

    /** {@inheritDoc} */
    @Override
    public Optional<LifeHoldEntity> lockByAccountAndChallenge(UUID accountId, String challengeId) {
        requireWriteTransaction();
        // Read first and lock the loaded row: a locking query would mark a row this
        // transaction already read as locked without reading it again (HOLD-06).
        return findByAccountAndChallenge(accountId, challengeId).map(this::lockFresh);
    }

    /** {@inheritDoc} */
    @Override
    public List<LifeHoldEntity> lockPendingByAccount(UUID accountId) {
        requireWriteTransaction();
        List<UUID> ids = entityManager.createQuery("select h.id from LifeHoldEntity h "
                        + "where h.accountId = :account and h.status = :status order by h.id", UUID.class)
                .setParameter(ACCOUNT, accountId)
                .setParameter(STATUS, LifeHoldStatus.PENDING)
                .getResultList();
        // One row at a time in id order, so concurrent callers never cross their
        // lock order. A hold resolved between the read and its lock is dropped
        // after the fresh reload.
        return ids.stream()
                .map(id -> entityManager.find(LifeHoldEntity.class, id))
                .filter(Objects::nonNull)
                .map(this::lockFresh)
                .filter(hold -> hold.getStatus() == LifeHoldStatus.PENDING)
                .toList();
    }

    private LifeHoldEntity lockFresh(LifeHoldEntity hold) {
        if (!hasWriteLock(hold)) {
            // Refresh keeps a prior unlocked read from leaving stale values.
            // Never refresh a second lock in the same transaction: it
            // would discard its own pending writes.
            entityManager.refresh(hold, LockModeType.PESSIMISTIC_WRITE);
        }
        return hold;
    }

    private boolean hasWriteLock(LifeHoldEntity hold) {
        LockModeType mode = entityManager.getLockMode(hold);
        return mode == LockModeType.PESSIMISTIC_WRITE || mode == LockModeType.PESSIMISTIC_FORCE_INCREMENT;
    }

    /** Rejects writes and locks outside an active, writable transaction. */
    private void requireWriteTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("An existing writable transaction is required");
        }
    }
}
