package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementEntry;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.MovementGrouping;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.MovementResource;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesLedgerEntryView;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.repositories.AnalyticQueries;
import ar.edu.utn.frc.tup.p4.repositories.PageOffset;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Native implementation: one UNION ALL picks the page (ledger, entry id, student, transaction) in
 * the order of the student histories, and then each ledger loads its entries of the page by id,
 * mapped exactly like those histories. The three tables keep created_datetime in UTC (the session
 * is UTC, MysqlConnectionConfig), so one order and one window bound fit them all.
 *
 * <p>Every row also carries the key of its transaction (tpi-accounting#456): its phase, from the
 * phase of its movement type, its reference (the order or the attempt; for an acquired or revoked
 * item, the order of the item) and, for a rectification, its revision. A transaction is the rows of
 * one account that share that key. By transaction, the page is a page of transactions, ordered by
 * their first entry, which is also what the window is applied to; every entry of a listed
 * transaction is returned, and a transaction is listed when any of its entries matches the
 * filters. That needs the whole history of the cohort, not only the window: a transaction whose
 * first entry is before the window is left out even when a later one is inside. The SQL is built
 * by {@link CourseMovementsSql}.</p>
 */
@Repository
@RequiredArgsConstructor
public class JpaCourseMovementsRepository implements CourseMovementsRepository {
    private static final String IDS = "ids";
    /** Column of the transaction key in a row of the page: resource, id, student, key. */
    private static final int TRANSACTION_COLUMN = 3;

    /** Transaction-scoped EntityManager proxy provided by Spring. */
    private final EntityManager entityManager;
    /** Time cap of the reads of the teachers' panel (SCALE-04, #528). */
    private final AnalyticQueries analyticQueries;

    /** {@inheritDoc} */
    @Override
    public List<CourseMovementEntry> findPage(String cohortId, CourseMovementsQuery query) {
        OptionalInt offset = PageOffset.of(query.page(), query.size());
        if (offset.isEmpty()) {
            return List.of();
        }
        if (query.grouping() == MovementGrouping.TRANSACTION) {
            return findTransactionPage(cohortId, query, offset.getAsInt());
        }
        String sql = CourseMovementsSql.entryPage(query);
        if (sql.isEmpty()) {
            return List.of();
        }
        @SuppressWarnings("unchecked")
        List<Object[]> keys = CourseMovementsSql.bind(analyticQueries.bounded(entityManager.createNativeQuery(sql)),
                        cohortId, query)
                .setFirstResult(offset.getAsInt())
                .setMaxResults(query.size())
                .getResultList();
        return hydrate(keys);
    }

    /** {@inheritDoc} */
    @Override
    public long count(String cohortId, CourseMovementsQuery query) {
        String sql = CourseMovementsSql.count(query);
        if (sql.isEmpty()) {
            return 0;
        }
        Object total = CourseMovementsSql.bind(analyticQueries.bounded(entityManager.createNativeQuery(sql)),
                        cohortId, query).getSingleResult();
        return ((Number) total).longValue();
    }

    // The transactions of the page with every entry of each one.
    private List<CourseMovementEntry> findTransactionPage(String cohortId, CourseMovementsQuery query, int offset) {
        @SuppressWarnings("unchecked")
        List<Object[]> keys = CourseMovementsSql.bind(analyticQueries.bounded(entityManager.createNativeQuery(
                CourseMovementsSql.transactionPage(query, offset))), cohortId, query).getResultList();
        return hydrate(keys);
    }

    // Loads each ledger's entries of the page by id and puts them back in the order of the page.
    private List<CourseMovementEntry> hydrate(List<Object[]> keys) {
        Map<MovementResource, List<UUID>> ids = keys.stream().collect(Collectors.groupingBy(
                JpaCourseMovementsRepository::resourceOf,
                Collectors.mapping(JpaCourseMovementsRepository::idOf, Collectors.toList())));
        Map<UUID, CourseMovementEntry> coins = coins(ids.getOrDefault(MovementResource.COINS, List.of()));
        Map<UUID, CourseMovementEntry> lives = lives(ids.getOrDefault(MovementResource.LIVES, List.of()));
        Map<UUID, ItemMovementEntryResponse> items = items(ids.getOrDefault(MovementResource.ITEMS, List.of()));
        return keys.stream().map(key -> switch (resourceOf(key)) {
            case COINS -> withStudent(coins.get(idOf(key)), text(key[2]), transactionRef(key[TRANSACTION_COLUMN]));
            case LIVES -> withStudent(lives.get(idOf(key)), text(key[2]), transactionRef(key[TRANSACTION_COLUMN]));
            case ITEMS -> new CourseMovementEntry(MovementResource.ITEMS, text(key[2]), null, null,
                    items.get(idOf(key)), null, null, transactionRef(key[TRANSACTION_COLUMN]));
        }).toList();
    }

    // The key without the account: an entry that joins nothing has no reference to show.
    private static String transactionRef(Object key) {
        String text = text(key);
        return CourseMovementsSql.isStandalone(text) ? null : text;
    }

    private static MovementResource resourceOf(Object... key) {
        return MovementResource.valueOf(text(key[0]));
    }

    private static UUID idOf(Object... key) {
        return UUID.fromString(text(key[1]));
    }

    private Map<UUID, CourseMovementEntry> coins(List<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<Object[]> rows = entityManager.createQuery("select e, reversal.id from CoinsLedgerEntryEntity e"
                        + " left join CoinsLedgerEntryEntity reversal"
                        + " on reversal.reversionOfId = e.id and reversal.accountId = e.accountId"
                        + " where e.id in :ids", Object[].class)
                .setParameter(IDS, ids).getResultList();
        return rows.stream().collect(Collectors.toMap(row -> ((CoinsLedgerEntryEntity) row[0]).getId(),
                row -> coinsEntry((CoinsLedgerEntryEntity) row[0], (UUID) row[1]), (first, second) -> first));
    }

    private Map<UUID, CourseMovementEntry> lives(List<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<Object[]> rows = entityManager.createQuery("select e, reversal.id from LivesLedgerEntryEntity e"
                        + " left join LivesLedgerEntryEntity reversal"
                        + " on reversal.reversionOfId = e.id and reversal.accountId = e.accountId"
                        + " where e.id in :ids", Object[].class)
                .setParameter(IDS, ids).getResultList();
        return rows.stream().collect(Collectors.toMap(row -> ((LivesLedgerEntryEntity) row[0]).getId(),
                row -> livesEntry((LivesLedgerEntryEntity) row[0], (UUID) row[1]), (first, second) -> first));
    }

    private Map<UUID, ItemMovementEntryResponse> items(List<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<Object[]> rows = entityManager.createQuery("select t, i from InventoryItemTransitionEntity t"
                        + " join InventoryItemEntity i on i.id = t.itemId where t.id in :ids", Object[].class)
                .setParameter(IDS, ids).getResultList();
        return rows.stream().collect(Collectors.toMap(row -> ((InventoryItemTransitionEntity) row[0]).getId(),
                row -> itemEntry((InventoryItemTransitionEntity) row[0], (InventoryItemEntity) row[1])));
    }

    // Same fields as JpaCoinsLedgerRepository.findAccountPage, plus who asked for a reversal or a
    // manual grant. The history of the student has neither: only the teaching staff sees who.
    private static CourseMovementEntry coinsEntry(CoinsLedgerEntryEntity e, UUID reversedBy) {
        LedgerEntryView view = new LedgerEntryView(e.getId(), e.getAmount(), e.getBalanceAfter(),
                e.getMovementType(), e.getSourceReferenceId(), e.getDescription(), e.getCreatedDatetime(),
                e.getReversionOfId(), reversedBy);
        boolean manual = e.getMovementType().isManualGrant();
        boolean reversal = e.getMovementType() == CoinMovementType.COINS_REVERSAL;
        return new CourseMovementEntry(MovementResource.COINS, null, view, null, null,
                reversal || manual ? e.getPerformedByActorRole() : null,
                manual ? e.getPerformedByActorId() : null, null);
    }

    // Same fields as JpaLivesLedgerRepository.toView, plus who asked for a reversal.
    private static CourseMovementEntry livesEntry(LivesLedgerEntryEntity e, UUID reversedBy) {
        LivesLedgerEntryView view = new LivesLedgerEntryView(e.getId(), e.getQuantity(), e.getLivesAfter(),
                e.getMovementType(), e.getSourceReferenceId(), e.getDescription(),
                e.getCreatedDatetime().atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC),
                e.getReversionOfId(), reversedBy);
        boolean reversal = e.getMovementType() == LifeMovementType.LIFE_REVERSAL;
        return new CourseMovementEntry(MovementResource.LIVES, null, null, view, null,
                reversal ? e.getPerformedByActorRole() : null, null, null);
    }

    // Same fields as JpaInventoryItemRepository.toMovement.
    private static ItemMovementEntryResponse itemEntry(InventoryItemTransitionEntity t, InventoryItemEntity item) {
        return new ItemMovementEntryResponse(t.getId(), t.getItemId(), item.getItemName(), item.getItemType(),
                t.getTransitionType(), t.getRemainingUsesAfter(), item.getMaxCharges(), t.getChallengeId(),
                item.getOrderId(), t.getCreatedDatetime().atZone(ZoneId.systemDefault()).toInstant());
    }

    private static CourseMovementEntry withStudent(CourseMovementEntry entry, String student, String transaction) {
        return new CourseMovementEntry(entry.resource(), student, entry.coins(), entry.lives(), entry.item(),
                entry.requestedByRole(), entry.requestedBy(), transaction);
    }

    private static String text(Object value) {
        return value.toString().trim();
    }
}
