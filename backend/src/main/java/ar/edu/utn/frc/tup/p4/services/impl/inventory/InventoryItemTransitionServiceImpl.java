package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.dtos.inventory.AttemptItemTransition;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes the registry of item transitions. Every method is MANDATORY: the
 * row commits or rolls back with the transition it records, never apart from
 * it. The insert ignores a repeat of the same item, attempt and kind.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class InventoryItemTransitionServiceImpl implements InventoryItemTransitionService {

    /** Rows of the registry, written by a native insert. */
    private final InventoryItemTransitionRepository repository;

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordAcquired(InventoryItemEntity item) {
        requireOnce(repository.registerIfAbsent(InventoryItemTransitionEntity.acquired(UUID.randomUUID(), item)),
                item, ItemTransitionType.ACQUIRED);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordRevoked(InventoryItemEntity item, ItemStatus before) {
        requireOnce(repository.registerIfAbsent(InventoryItemTransitionEntity.revoked(UUID.randomUUID(), item,
                before)), item, ItemTransitionType.REVOKED);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordExpired(InventoryItemEntity item, ItemStatus before) {
        requireOnce(repository.registerIfAbsent(InventoryItemTransitionEntity.expired(UUID.randomUUID(), item,
                before)), item, ItemTransitionType.EXPIRED);
    }

    // An item is created once per order and revoked once (REVOKED is terminal), both
    // under the lock of the account: a repeat means the registry is broken. The
    // movement itself already happened and is not undone for a history row.
    private static void requireOnce(int inserted, InventoryItemEntity item, ItemTransitionType type) {
        if (inserted == 0) {
            log.error("CRITICAL: the {} of item {} was already recorded", type, item.getId());
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordReserved(InventoryItemEntity item, String challengeId) {
        register(item, challengeId, ItemTransitionType.RESERVED, false);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordReleased(InventoryItemEntity item, String challengeId) {
        register(item, challengeId, ItemTransitionType.RELEASED, false);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordResolved(InventoryItemEntity item, String challengeId, boolean chargeSpent) {
        register(item, challengeId, ItemTransitionType.RESOLVED, chargeSpent);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordLateResolved(InventoryItemEntity item, String challengeId, ItemStatus before,
                                   boolean chargeSpent) {
        int inserted = repository.registerIfAbsent(InventoryItemTransitionEntity.lateResolved(UUID.randomUUID(),
                item, challengeId, before, chargeSpent));
        if (inserted == 0) {
            reportRepeated(item, challengeId, ItemTransitionType.RESOLVED, chargeSpent);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordRestored(InventoryItemEntity item, String challengeId, ItemStatus before) {
        int inserted = repository.registerIfAbsent(InventoryItemTransitionEntity.restored(UUID.randomUUID(),
                item, challengeId, before));
        if (inserted == 0) {
            // The item already got the charge: not recording it would leave the
            // registry short, so everything rolls back.
            log.error("CRITICAL: the restored charge of item {} in attempt {} was already recorded", item.getId(),
                    challengeId);
            throw new IllegalStateException("The charge of item " + item.getId() + " in attempt " + challengeId
                    + " was already given back");
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordRectificationSpent(InventoryItemEntity item, String challengeId, ItemStatus before,
                                         int revision) {
        requireRecorded(repository.registerIfAbsent(InventoryItemTransitionEntity.rectificationSpent(
                UUID.randomUUID(), item, challengeId, before, revision)), item, challengeId, revision);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordRectificationRestored(InventoryItemEntity item, String challengeId, ItemStatus before,
                                            int revision) {
        requireRecorded(repository.registerIfAbsent(InventoryItemTransitionEntity.rectificationRestored(
                UUID.randomUUID(), item, challengeId, before, revision)), item, challengeId, revision);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<AttemptItemTransition> findAttemptEffectTransitions(UUID accountId, String challengeId) {
        return repository.findAttemptEffectTransitions(accountId, challengeId);
    }

    // A revision is applied once, under the lock of the account: a repeat means the
    // registry is broken, and not recording it would leave the charges short, so
    // everything rolls back.
    private static void requireRecorded(int inserted, InventoryItemEntity item, String challengeId, int revision) {
        if (inserted == 0) {
            log.error("CRITICAL: the charge of item {} in attempt {} was already recorded for revision {}",
                    item.getId(), challengeId, revision);
            throw new IllegalStateException("The charge movement of item " + item.getId() + " in attempt "
                    + challengeId + " was already recorded for revision " + revision);
        }
    }

    private void register(InventoryItemEntity item, String challengeId, ItemTransitionType type,
                          boolean chargeSpent) {
        int inserted = repository.registerIfAbsent(
                InventoryItemTransitionEntity.of(UUID.randomUUID(), item, challengeId, type, chargeSpent));
        if (inserted == 0) {
            reportRepeated(item, challengeId, type, chargeSpent);
        }
    }

    // A reservation or a release can repeat (a retry): nothing is lost.
    // A resolution that spent a charge cannot, because challenge_settlements
    // stops a second closure first. If one did, the charge would be missing
    // from the registry and a reversal would give back less than was spent.
    private static void reportRepeated(InventoryItemEntity item, String challengeId, ItemTransitionType type,
                                       boolean chargeSpent) {
        if (type == ItemTransitionType.RESOLVED && chargeSpent) {
            log.error("CRITICAL: the spent charge of item {} in attempt {} was not recorded: the registry"
                    + " already has that resolution", item.getId(), challengeId);
            return;
        }
        log.debug("The {} of item {} in attempt {} was already recorded", type, item.getId(), challengeId);
    }
}
