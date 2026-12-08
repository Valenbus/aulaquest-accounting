package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.dtos.inventory.AttemptItemTransition;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * In-memory registry of item transitions for tests that do not use MySQL (H2
 * has no ON DUPLICATE KEY). It keeps the rows and, like the UNIQUE of the
 * table, ignores a repeat of the same item, attempt and kind of transition.
 * <p>What it does not do, so no test of H2 relies on it: it does not roll back with the transaction, it does
 * not apply the CHECKs or the foreign keys, and it is not thread-safe. Rollback, constraints and concurrency
 * are proved against MySQL in {@code InventoryItemTransitionsMySqlIntegrationTest} and
 * {@code InventoryItemTransitionRepositoryMySqlIntegrationTest}.
 */
public final class InMemoryItemTransitions implements InventoryItemTransitionRepository {

    /** Rows in the order they were written. */
    private final List<InventoryItemTransitionEntity> rows = new ArrayList<>();
    /** Keys already written: item, attempt and kind. */
    private final Set<String> keys = new HashSet<>();

    @Override
    public int registerIfAbsent(InventoryItemTransitionEntity transition) {
        String key = transition.getItemId() + "|" + transition.getChallengeId() + "|"
                + transition.getTransitionType() + "|" + (transition.getResultRevision() == null ? 0
                : transition.getResultRevision());
        if (!keys.add(key)) {
            return 0;
        }
        rows.add(transition);
        return 1;
    }

    @Override
    public List<UUID> findSpentItemIds(UUID accountId, String challengeId) {
        return rows.stream()
                .filter(row -> row.getAccountId().equals(accountId) && challengeId.equals(row.getChallengeId()))
                .collect(java.util.stream.Collectors.groupingBy(InventoryItemTransitionEntity::getItemId,
                        java.util.stream.Collectors.summingInt(InMemoryItemTransitions::netCharge)))
                .entrySet().stream().filter(entry -> entry.getValue() > 0)
                .map(java.util.Map.Entry::getKey).toList();
    }

    // The same rule as the SQL: charges spent minus charges that a rectification gave back.
    private static int netCharge(InventoryItemTransitionEntity row) {
        return switch (row.getTransitionType()) {
            case RESOLVED -> row.isChargeSpent() ? 1 : 0;
            case RECTIFICATION_SPENT -> 1;
            case RECTIFICATION_RESTORED -> -1;
            default -> 0;
        };
    }

    @Override
    public List<UUID> findClosureSpentItemIds(UUID accountId, String challengeId) {
        return rows.stream()
                .filter(row -> row.getAccountId().equals(accountId) && challengeId.equals(row.getChallengeId())
                        && row.getTransitionType() == ItemTransitionType.RESOLVED && row.isChargeSpent())
                .map(InventoryItemTransitionEntity::getItemId).distinct().toList();
    }

    @Override
    public List<UUID> findResolvedShieldItemIds(UUID accountId, String challengeId) {
        // The item effect lives in the item, which this registry does not know.
        return List.of();
    }

    @Override
    public List<UUID> findReleasedUnresolvedItemIds(UUID accountId, String challengeId) {
        List<UUID> resolved = idsOf(accountId, challengeId, ItemTransitionType.RESOLVED);
        return idsOf(accountId, challengeId, ItemTransitionType.RELEASED).stream()
                .filter(id -> !resolved.contains(id)).sorted().toList();
    }

    private List<UUID> idsOf(UUID accountId, String challengeId, ItemTransitionType type) {
        return rows.stream()
                .filter(row -> row.getAccountId().equals(accountId) && challengeId.equals(row.getChallengeId())
                        && row.getTransitionType() == type)
                .map(InventoryItemTransitionEntity::getItemId).distinct().toList();
    }

    @Override
    public List<UUID> findRestoredItemIds(UUID accountId, String challengeId) {
        return rows.stream()
                .filter(row -> row.getAccountId().equals(accountId) && challengeId.equals(row.getChallengeId())
                        && row.getTransitionType() == ItemTransitionType.CHARGE_RESTORED)
                .map(InventoryItemTransitionEntity::getItemId).distinct().toList();
    }

    @Override
    public List<AttemptItemTransition> findAttemptEffectTransitions(UUID accountId, String challengeId) {
        // The item copy lives in the item, which this registry does not know.
        return List.of();
    }

    /**
     * Rows written so far.
     * @return a copy, in writing order
     */
    public List<InventoryItemTransitionEntity> rows() {
        return List.copyOf(rows);
    }
}
