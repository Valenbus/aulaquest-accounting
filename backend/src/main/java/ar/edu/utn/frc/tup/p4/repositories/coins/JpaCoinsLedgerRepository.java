package ar.edu.utn.frc.tup.p4.repositories.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.repositories.PageOffset;
import ar.edu.utn.frc.tup.p4.repositories.PersistenceFailures;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.TypedQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.stream.Collectors;

/** JPA implementation restricted to the append-only coins_ledgers table. */
@Repository
@RequiredArgsConstructor
public class JpaCoinsLedgerRepository implements CoinsLedgerRepository {
    /** Name of the account parameter of the queries. */
    private static final String ACCOUNT_ID = "accountId";
    /** Name of the attempt parameter of the queries. */
    private static final String CHALLENGE_ID = "challengeId";
    /** Movements that credit or adjust the coins of an attempt. */
    private static final List<CoinMovementType> CHALLENGE_TYPES = List.of(CoinMovementType.CHALLENGE_CREDIT,
            CoinMovementType.CHALLENGE_BONUS_CREDIT, CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT,
            CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT);
    /** The two movements that credit the coins of an attempt when it closes. */
    private static final List<CoinMovementType> CLOSURE_CREDIT_TYPES = List.of(CoinMovementType.CHALLENGE_CREDIT,
            CoinMovementType.CHALLENGE_BONUS_CREDIT);
    /** Guessed capacity of the paged history query text. */
    private static final int PAGE_QUERY_CAPACITY = 600;
    /** Guessed capacity of the counting query text. */
    private static final int COUNT_QUERY_CAPACITY = 300;
    /** Transaction-scoped EntityManager proxy provided by Spring. */
    private final EntityManager entityManager;

    /** {@inheritDoc} */
    @Override
    public void insert(CoinsLedgerEntryEntity entry) {
        requireWriteTransaction();
        try {
            entityManager.persist(entry);
            // Flushed eagerly so a concurrent reversal's unique-constraint violation on
            // reversion_of_id surfaces here, inside the writer's own transaction, instead
            // of at an unrelated later flush or at the caller's commit. Translated
            // explicitly instead of relying on Spring AOP exception translation, which
            // this module's own callers should not have to assume is wired up. Only a
            // real constraint is a DataIntegrityViolationException: a lock timeout or a
            // deadlock stays contention (#516, COIN-05).
            entityManager.flush();
        } catch (PersistenceException failure) {
            throw PersistenceFailures.translate(failure, "Ledger entry violates a database constraint");
        }
    }

    /** {@inheritDoc} */
    @Override
    public Optional<CoinsLedgerEntryEntity> findById(UUID id) {
        return Optional.ofNullable(entityManager.find(CoinsLedgerEntryEntity.class, id));
    }

    /** {@inheritDoc} */
    @Override
    public Optional<CoinsLedgerEntryEntity> findByReversionOfIdForUpdate(UUID originalId) {
        requireWriteTransaction();
        // A locking read (FOR UPDATE) sees the latest committed rows; a plain
        // read would reuse the REPEATABLE READ snapshot, which may predate a
        // reversal committed while this transaction waited for the lock.
        return entityManager.createQuery("select e from CoinsLedgerEntryEntity e "
                        + "where e.reversionOfId = :original", CoinsLedgerEntryEntity.class)
                .setParameter("original", originalId)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultStream().findFirst();
    }

    /** {@inheritDoc} */
    @Override
    public List<LedgerEntryView> findAccountPage(UUID accountId, Instant from, Instant to, int page, int size) {
        if (size <= 0) {
            throw new IllegalArgumentException("Page size must be greater than zero");
        }
        rejectInvertedWindow(from, to);
        OptionalInt offset = PageOffset.of(page, size);
        if (offset.isEmpty()) {
            return List.of();
        }
        StringBuilder query = new StringBuilder(PAGE_QUERY_CAPACITY);
        query.append("select new ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView(e.id, e.amount, "
                + "e.balanceAfter, e.movementType, e.sourceReferenceId, e.description, e.createdDatetime, "
                + "e.reversionOfId, reversal.id) from CoinsLedgerEntryEntity e "
                + "left join CoinsLedgerEntryEntity reversal on reversal.reversionOfId = e.id "
                + "and reversal.accountId = e.accountId where e.accountId = :account");
        boolean filtered = false;
        if (from != null) {
            query.append(" and e.createdDatetime >= :from");
            filtered = true;
        }
        if (to != null) {
            query.append(" and e.createdDatetime < :to");
            filtered = true;
        }
        TypedQuery<LedgerEntryView> typed = entityManager.createQuery(
                query.append(" order by e.createdDatetime desc, e.id desc").toString(), LedgerEntryView.class)
                .setParameter("account", accountId)
                .setFirstResult(offset.getAsInt())
                .setMaxResults(size);
        if (filtered) {
            applyWindow(typed, from, to);
        }
        return typed.getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public long countAccountEntries(UUID accountId, Instant from, Instant to) {
        rejectInvertedWindow(from, to);
        StringBuilder query = new StringBuilder(COUNT_QUERY_CAPACITY);
        query.append("select count(e) from CoinsLedgerEntryEntity e where e.accountId = :account");
        boolean filtered = false;
        if (from != null) {
            query.append(" and e.createdDatetime >= :from");
            filtered = true;
        }
        if (to != null) {
            query.append(" and e.createdDatetime < :to");
            filtered = true;
        }
        TypedQuery<Long> typed = entityManager.createQuery(query.toString(), Long.class)
                .setParameter("account", accountId);
        if (filtered) {
            applyWindow(typed, from, to);
        }
        return typed.getSingleResult();
    }

    /** {@inheritDoc} */
    @Override
    public BigDecimal sumAmountByAccount(UUID accountId) {
        BigDecimal sum = entityManager.createQuery("select sum(e.amount) from CoinsLedgerEntryEntity e "
                        + "where e.accountId = :account", BigDecimal.class)
                .setParameter("account", accountId)
                .getSingleResult();
        return sum == null ? BigDecimal.ZERO : sum;
    }

    /** {@inheritDoc} */
    @Override
    public Map<UUID, BigDecimal> sumAmountByAccounts(Collection<UUID> accountIds) {
        if (accountIds.isEmpty()) {
            return Map.of();
        }
        List<Object[]> rows = entityManager.createQuery("select e.accountId, sum(e.amount)"
                        + " from CoinsLedgerEntryEntity e where e.accountId in :accountIds group by e.accountId",
                        Object[].class)
                .setParameter("accountIds", accountIds)
                .getResultList();
        return rows.stream().collect(Collectors.toMap(row -> (UUID) row[0], row -> (BigDecimal) row[1]));
    }

    /** {@inheritDoc} */
    @Override
    public boolean existsChallengeCredit(UUID accountId, String challengeId) {
        Long count = entityManager.createQuery("select count(e) from CoinsLedgerEntryEntity e "
                        + "where e.movementType in :movementTypes and e.accountId = :accountId "
                        + "and e.sourceReferenceId = :challengeId", Long.class)
                .setParameter("movementTypes", CLOSURE_CREDIT_TYPES)
                .setParameter(ACCOUNT_ID, accountId)
                .setParameter(CHALLENGE_ID, challengeId)
                .getSingleResult();
        return count > 0;
    }

    /** {@inheritDoc} */
    @Override
    public Optional<CoinsLedgerEntryEntity> findChestReward(String attemptId) {
        return entityManager.createQuery(
                        "select e from CoinsLedgerEntryEntity e where e.movementType = :movementType "
                        + "and e.sourceReferenceId = :attemptId",
                        CoinsLedgerEntryEntity.class)
                .setParameter("movementType", CoinMovementType.CHEST_REWARD_CREDIT)
                .setParameter("attemptId", attemptId)
                .getResultStream().findFirst();
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinsLedgerEntryEntity> findChallengeAcreditations(UUID accountId, String challengeId) {
        return entityManager.createQuery("select e from CoinsLedgerEntryEntity e "
                        + "where e.movementType in :movementTypes and e.accountId = :accountId "
                        + "and e.sourceReferenceId = :challengeId order by e.createdDatetime, e.id",
                        CoinsLedgerEntryEntity.class)
                .setParameter("movementTypes", CHALLENGE_TYPES)
                .setParameter(ACCOUNT_ID, accountId)
                .setParameter(CHALLENGE_ID, challengeId)
                .getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public BigDecimal sumChallengeNetAmount(UUID accountId, String challengeId) {
        return entityManager.createQuery("select coalesce(sum(e.amount), 0) from CoinsLedgerEntryEntity e "
                        + "where e.accountId = :accountId and e.sourceReferenceId = :challengeId "
                        + "and (e.movementType in :types or (e.movementType = :reversal and e.reversionOfId in "
                        + "(select o.id from CoinsLedgerEntryEntity o where o.accountId = :accountId "
                        + "and o.sourceReferenceId = :challengeId and o.movementType in :types)))",
                        BigDecimal.class)
                .setParameter(ACCOUNT_ID, accountId)
                .setParameter(CHALLENGE_ID, challengeId)
                .setParameter("types", CHALLENGE_TYPES)
                .setParameter("reversal", CoinMovementType.COINS_REVERSAL)
                .getSingleResult();
    }

    /** {@inheritDoc} */
    @Override
    public boolean existsChallengeReversal(UUID accountId, String challengeId) {
        Long count = entityManager.createQuery("select count(e) from CoinsLedgerEntryEntity e "
                        + "where e.accountId = :accountId and e.movementType = :reversal "
                        + "and e.reversionOfId in (select o.id from CoinsLedgerEntryEntity o "
                        + "where o.accountId = :accountId and o.sourceReferenceId = :challengeId "
                        + "and o.movementType in :types)", Long.class)
                .setParameter(ACCOUNT_ID, accountId)
                .setParameter(CHALLENGE_ID, challengeId)
                .setParameter("types", CHALLENGE_TYPES)
                .setParameter("reversal", CoinMovementType.COINS_REVERSAL)
                .getSingleResult();
        return count > 0;
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinMovementType> findMovementTypesByReference(UUID accountId, String sourceReferenceId) {
        return entityManager.createQuery("select e.movementType from CoinsLedgerEntryEntity e "
                        + "where e.accountId = :accountId and e.sourceReferenceId = :reference", CoinMovementType.class)
                .setParameter(ACCOUNT_ID, accountId)
                .setParameter("reference", sourceReferenceId)
                .getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinsLedgerEntryEntity> findOrderEntries(UUID accountId, String orderId) {
        return entityManager.createQuery("select e from CoinsLedgerEntryEntity e where "
                        + "e.accountId = :accountId and e.sourceReferenceId = :orderId "
                        + "and e.movementType <> :reversal order by e.createdDatetime, e.id",
                        CoinsLedgerEntryEntity.class)
                .setParameter(ACCOUNT_ID, accountId)
                .setParameter("orderId", orderId)
                .setParameter("reversal", CoinMovementType.COINS_REVERSAL)
                .getResultList();
    }

    private void applyWindow(TypedQuery<?> typed, Instant from, Instant to) {
        if (from != null) {
            typed.setParameter("from", from);
        }
        if (to != null) {
            typed.setParameter("to", to);
        }
    }

    private void rejectInvertedWindow(Instant from, Instant to) {
        if (from != null && to != null && !from.isBefore(to)) {
            throw new IllegalArgumentException("Time window is inverted or empty");
        }
    }

    private void requireWriteTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("An existing writable transaction is required");
        }
    }
}
