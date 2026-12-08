package ar.edu.utn.frc.tup.p4.repositories.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.AttemptItemTransition;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Adapts the registry to its native statement. It is MANDATORY: outside a
 * transaction it fails, instead of committing the row apart from the
 * transition it records.
 */
@Repository
@RequiredArgsConstructor
public class InventoryItemTransitionRepositoryAdapter implements InventoryItemTransitionRepository {

    /** Column of the remaining uses in the effect rows. */
    private static final int REMAINING_USES_COL = 3;
    /** Column of the result revision in the effect rows. */
    private static final int REVISION_COL = 4;
    /** Column of the creation datetime in the effect rows. */
    private static final int CREATED_COL = 5;
    /** Column of the item name in the effect rows. */
    private static final int NAME_COL = 6;
    /** Column of the item type in the effect rows. */
    private static final int TYPE_COL = 7;
    /** Column of the item effect in the effect rows. */
    private static final int EFFECT_COL = 8;
    /** Column of the icon shape in the effect rows. */
    private static final int SHAPE_COL = 9;
    /** Column of the icon variant in the effect rows. */
    private static final int VARIANT_COL = 10;
    /** Column of the charge ceiling in the effect rows. */
    private static final int MAX_CHARGES_COL = 11;

    /** Spring Data access with the native statement. */
    private final JpaInventoryItemTransitionRepository jpaRepository;

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int registerIfAbsent(InventoryItemTransitionEntity transition) {
        return jpaRepository.registerIfAbsent(transition);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> findSpentItemIds(UUID accountId, String challengeId) {
        return jpaRepository.findSpentItemIds(accountId.toString(), challengeId).stream()
                .map(UUID::fromString).toList();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> findClosureSpentItemIds(UUID accountId, String challengeId) {
        return jpaRepository.findClosureSpentItemIds(accountId.toString(), challengeId).stream()
                .map(UUID::fromString).toList();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> findRestoredItemIds(UUID accountId, String challengeId) {
        return jpaRepository.findRestoredItemIds(accountId.toString(), challengeId).stream()
                .map(UUID::fromString).toList();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> findResolvedShieldItemIds(UUID accountId, String challengeId) {
        return jpaRepository.findResolvedShieldItemIds(accountId.toString(), challengeId).stream()
                .map(UUID::fromString).toList();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> findReleasedUnresolvedItemIds(UUID accountId, String challengeId) {
        return jpaRepository.findReleasedUnresolvedItemIds(accountId.toString(), challengeId).stream()
                .map(UUID::fromString).toList();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<AttemptItemTransition> findAttemptEffectTransitions(UUID accountId, String challengeId) {
        return jpaRepository.findAttemptEffectRows(accountId.toString(), challengeId).stream()
                .map(InventoryItemTransitionRepositoryAdapter::toTransition).toList();
    }

    private static AttemptItemTransition toTransition(Object... row) {
        return new AttemptItemTransition(
                UUID.fromString((String) row[0]),
                ItemTransitionType.valueOf((String) row[1]),
                toBoolean(row[2]),
                toInteger(row[REMAINING_USES_COL]),
                toInteger(row[REVISION_COL]),
                toInstant(row[CREATED_COL]),
                (String) row[NAME_COL],
                (String) row[TYPE_COL],
                (String) row[EFFECT_COL],
                toInteger(row[SHAPE_COL]),
                (String) row[VARIANT_COL],
                toInteger(row[MAX_CHARGES_COL]));
    }

    private static boolean toBoolean(Object value) {
        return value instanceof Boolean flag ? flag : ((Number) value).intValue() != 0;
    }

    private static Integer toInteger(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    // The statement formats the UTC column as text: no JVM zone can shift it.
    private static Instant toInstant(Object value) {
        return Instant.parse((String) value);
    }
}
