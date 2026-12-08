package ar.edu.utn.frc.tup.p4.repositories.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementEntryResponse;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.repositories.PageOffset;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * JPA implementation restricted to the inventory_items table; it only reads
 * its ledger (inventory_item_transitions) for the movement history.
 */
@Repository
@RequiredArgsConstructor
public class JpaInventoryItemRepository implements InventoryItemRepository {
    /** Named parameter used by account-scoped queries. */
    private static final String ACCOUNT_PARAM = "account";
    /** Named parameter of the REVOKED state, which the inventory never lists. */
    private static final String REVOKED_PARAM = "revoked";
    /** Projection of the inventory queries; the WHERE is appended. */
    private static final String SELECT_ITEM_VIEWS =
            "select new ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemView("
            + "i.id, i.itemName, i.itemType, i.status, i.createdDatetime, i.catalogItemId, "
            + "i.itemEffect, i.applicableChallengeScope, i.maxCharges, i.remainingUses, "
            + "i.durationMinutes, i.expiresAt, i.equippedRow, i.iconShape, i.iconVariant, i.usableInExams) "
            + "from InventoryItemEntity i ";
    /** Order of the inventory queries: newest first, ties broken by id. */
    private static final String ITEM_VIEWS_ORDER = "order by i.createdDatetime desc, i.id desc";
    /** Kinds shown as they are; RESOLVED only with a spent charge. */
    private static final List<ItemTransitionType> LISTED_MOVEMENTS = List.of(ItemTransitionType.ACQUIRED,
            ItemTransitionType.REVOKED, ItemTransitionType.CHARGE_RESTORED,
            ItemTransitionType.RECTIFICATION_SPENT, ItemTransitionType.RECTIFICATION_RESTORED);
    /** Shared FROM and WHERE of the movement history; the window is appended. */
    private static final String MOVEMENTS_FROM = " from InventoryItemTransitionEntity t "
            + "join InventoryItemEntity i on i.id = t.itemId where t.accountId = :account "
            + "and (t.transitionType in :listed or (t.transitionType = :resolved and t.chargeSpent = true))";

    /** Transaction-scoped EntityManager proxy provided by Spring. */
    private final EntityManager entityManager;

    /** {@inheritDoc} */
    @Override
    public Optional<InventoryItemEntity> findById(UUID id) {
        return Optional.ofNullable(entityManager.find(InventoryItemEntity.class, id));
    }

    /** {@inheritDoc} */
    @Override
    public List<InventoryItemEntity> findByAccountId(UUID accountId) {
        return entityManager.createQuery("select i from InventoryItemEntity i where i.accountId = :account "
                        + "order by i.id", InventoryItemEntity.class)
                .setParameter(ACCOUNT_PARAM, accountId).getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<InventoryItemEntity> lockByAccountIdAndOrderId(UUID accountId, String orderId) {
        requireWriteTransaction();
        // Locking read: under REPEATABLE READ a plain read would answer from the
        // snapshot the account lookup fixed, and miss a credit committed meanwhile.
        Optional<InventoryItemEntity> found = entityManager.createQuery("select i from InventoryItemEntity i "
                        + "where i.accountId = :account and i.orderId = :order", InventoryItemEntity.class)
                .setParameter(ACCOUNT_PARAM, accountId).setParameter("order", orderId)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultStream().findFirst();
        found.ifPresent(item -> entityManager.refresh(item, LockModeType.PESSIMISTIC_WRITE));
        return found;
    }

    /** {@inheritDoc} */
    @Override
    public List<InventoryItemEntity> findByAccountIdAndReservedChallengeIdAndStatus(
            UUID accountId, String challengeId, ItemStatus status) {
        return entityManager.createQuery("select i from InventoryItemEntity i where i.accountId = :account "
                        + "and i.reservedChallengeId = :challenge and i.status = :status order by i.id",
                        InventoryItemEntity.class)
                .setParameter(ACCOUNT_PARAM, accountId).setParameter("challenge", challengeId)
                .setParameter("status", status).getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public List<InventoryItemEntity> findByAccountIdAndStatusIn(UUID accountId, Collection<ItemStatus> statuses) {
        return entityManager.createQuery("select i from InventoryItemEntity i where i.accountId = :account "
                        + "and i.status in :statuses order by i.id", InventoryItemEntity.class)
                .setParameter(ACCOUNT_PARAM, accountId).setParameter("statuses", statuses).getResultList();
    }

    /** {@inheritDoc} */
    @Override
    // INV-01: sin filtrar por is_active. La baja de la cuenta marca inactivos
    // sus items, y la regla es que un boost por tiempo vence tambien en una
    // cuenta inactiva.
    public List<UUID> findExpiredIds(Instant now, int limit) {
        return entityManager.createQuery("select i.id from InventoryItemEntity i "
                        + "where i.durationMinutes is not null "
                        + "and i.status in :statuses and i.expiresAt is not null and i.expiresAt <= :now "
                        + "order by i.expiresAt, i.id", UUID.class)
                .setParameter("statuses", List.of(ItemStatus.AVAILABLE, ItemStatus.EQUIPPED))
                .setParameter("now", now)
                .setMaxResults(limit)
                .getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<InventoryItemEntity> lockById(UUID id) {
        requireWriteTransaction();
        return findById(id).map(this::lockFresh);
    }

    /** {@inheritDoc} */
    @Override
    public List<InventoryItemEntity> lockByAccountIdAndReservedChallengeIdAndStatus(
            UUID accountId, String challengeId, ItemStatus status) {
        requireWriteTransaction();
        return findByAccountIdAndReservedChallengeIdAndStatus(accountId, challengeId, status).stream()
                .map(this::lockFresh).toList();
    }

    /** {@inheritDoc} */
    @Override
    public List<InventoryItemEntity> lockByAccountId(UUID accountId) {
        requireWriteTransaction();
        // One locking statement over the account_id index: it also blocks
        // inserts into that range, which locking rows one by one would not.
        List<InventoryItemEntity> locked = entityManager.createQuery("select i from InventoryItemEntity i "
                        + "where i.accountId = :account order by i.id", InventoryItemEntity.class)
                .setParameter(ACCOUNT_PARAM, accountId)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
        // A row this transaction already read comes back as the old copy, so
        // reload it. The reload is itself a locking read: a plain refresh
        // would answer from the transaction snapshot under REPEATABLE READ and
        // hand back the very values this lock was taken to supersede.
        locked.forEach(item -> entityManager.refresh(item, LockModeType.PESSIMISTIC_WRITE));
        return locked;
    }

    /** {@inheritDoc} */
    @Override
    public void insert(InventoryItemEntity item) {
        requireWriteTransaction();
        entityManager.persist(item);
    }

    /** {@inheritDoc} */
    @Override
    public List<InventoryItemView> findViewsByAccountId(UUID accountId) {
        return entityManager.createQuery(SELECT_ITEM_VIEWS
                        + "where i.accountId = :account and i.status <> :revoked " + ITEM_VIEWS_ORDER,
                        InventoryItemView.class)
                .setParameter(ACCOUNT_PARAM, accountId).setParameter(REVOKED_PARAM, ItemStatus.REVOKED)
                .getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public List<InventoryItemView> findViewsByAccountId(UUID accountId, Collection<ItemStatus> statuses) {
        if (statuses.isEmpty()) {
            throw new IllegalArgumentException("statuses must not be empty");
        }
        return entityManager.createQuery(SELECT_ITEM_VIEWS
                        + "where i.accountId = :account and i.status in :statuses and i.status <> :revoked "
                        + ITEM_VIEWS_ORDER,
                        InventoryItemView.class)
                .setParameter(ACCOUNT_PARAM, accountId).setParameter("statuses", statuses)
                .setParameter(REVOKED_PARAM, ItemStatus.REVOKED)
                .getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public InventoryHistoryPage findHistoryByAccountId(UUID accountId, int page, int size) {
        if (page < 0 || size < 1) {
            throw new IllegalArgumentException("Page must not be negative and size must be at least 1");
        }
        long total = entityManager.createQuery("select count(i) from InventoryItemEntity i "
                        + "where i.accountId = :account", Long.class)
                .setParameter(ACCOUNT_PARAM, accountId).getSingleResult();
        long offset = (long) page * size;
        if (offset >= total) {
            return new InventoryHistoryPage(List.of(), total);
        }
        List<InventoryItemHistoryView> rows = entityManager.createQuery(
                        "select new ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemHistoryView("
                        + "i.id, i.itemName, i.itemType, i.status, i.orderId, i.consumedChallengeId, "
                        + "i.consumedDatetime, i.createdDatetime) from InventoryItemEntity i "
                        + "where i.accountId = :account order by i.createdDatetime desc, i.id desc",
                        InventoryItemHistoryView.class)
                .setParameter(ACCOUNT_PARAM, accountId)
                .setFirstResult((int) offset).setMaxResults(size).getResultList();
        return new InventoryHistoryPage(rows, total);
    }

    /** {@inheritDoc} */
    @Override
    public List<ItemMovementEntryResponse> findMovements(UUID accountId, Instant from, Instant to, int page,
                                                         int size) {
        if (page < 0 || size < 1) {
            throw new IllegalArgumentException("Page must not be negative and size must be at least 1");
        }
        OptionalInt offset = PageOffset.of(page, size);
        if (offset.isEmpty()) {
            return List.of();
        }
        List<Object[]> rows = bindMovements(entityManager.createQuery("select t, i" + MOVEMENTS_FROM + window(from, to)
                        + " order by t.createdDatetime desc, t.id desc", Object[].class), accountId, from, to)
                .setFirstResult(offset.getAsInt()).setMaxResults(size).getResultList();
        return rows.stream().map(JpaInventoryItemRepository::toMovement).toList();
    }

    /** {@inheritDoc} */
    @Override
    public long countMovements(UUID accountId, Instant from, Instant to) {
        return bindMovements(entityManager.createQuery("select count(t)" + MOVEMENTS_FROM + window(from, to),
                Long.class), accountId, from, to).getSingleResult();
    }

    private static String window(Instant from, Instant to) {
        return (from == null ? "" : " and t.createdDatetime >= :from")
                + (to == null ? "" : " and t.createdDatetime < :to");
    }

    // The ledger stores UTC: NOW(6) in a UTC session. The driver converts a
    // LocalDateTime between UTC and the JVM zone, so the window and toMovement
    // go through the JVM zone; ZoneOffset.UTC would shift them by its offset
    // (InventoryMovementsTimeZoneMySqlIntegrationTest, #532).
    private static <T> TypedQuery<T> bindMovements(TypedQuery<T> query, UUID accountId, Instant from, Instant to) {
        query.setParameter(ACCOUNT_PARAM, accountId)
                .setParameter("listed", LISTED_MOVEMENTS)
                .setParameter("resolved", ItemTransitionType.RESOLVED);
        if (from != null) {
            query.setParameter("from", LocalDateTime.ofInstant(from, ZoneId.systemDefault()));
        }
        if (to != null) {
            query.setParameter("to", LocalDateTime.ofInstant(to, ZoneId.systemDefault()));
        }
        return query;
    }

    private static ItemMovementEntryResponse toMovement(Object... row) {
        InventoryItemTransitionEntity t = (InventoryItemTransitionEntity) row[0];
        InventoryItemEntity item = (InventoryItemEntity) row[1];
        return new ItemMovementEntryResponse(t.getId(), t.getItemId(), item.getItemName(), item.getItemType(),
                t.getTransitionType(), t.getRemainingUsesAfter(), item.getMaxCharges(), t.getChallengeId(),
                item.getOrderId(), t.getCreatedDatetime().atZone(ZoneId.systemDefault()).toInstant());
    }

    private InventoryItemEntity lockFresh(InventoryItemEntity item) {
        if (entityManager.getLockMode(item) != LockModeType.PESSIMISTIC_WRITE) {
            // Refresh avoids stale first-level-cache values after an unlocked read.
            entityManager.refresh(item, LockModeType.PESSIMISTIC_WRITE);
        }
        return item;
    }

    private void requireWriteTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("An existing writable transaction is required");
        }
    }
}
