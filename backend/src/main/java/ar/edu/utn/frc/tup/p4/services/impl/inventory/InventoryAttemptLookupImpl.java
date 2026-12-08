package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAttemptLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Reads straight from the repository: no flag, so it exists wherever the
 * repository does.
 */
@Service
@RequiredArgsConstructor
public class InventoryAttemptLookupImpl implements InventoryAttemptLookup {

    /** Items. */
    private final InventoryItemRepository items;

    /** Item transitions. */
    private final InventoryItemTransitionRepository transitions;

    /** {@inheritDoc} */
    @Override
    public int countReserved(UUID accountId, String attemptId) {
        return items.findByAccountIdAndReservedChallengeIdAndStatus(accountId, attemptId, ItemStatus.RESERVED)
                .size();
    }

    /** {@inheritDoc} */
    @Override
    public List<UUID> findClosureSpentItemIds(UUID accountId, String attemptId) {
        return transitions.findClosureSpentItemIds(accountId, attemptId);
    }

    /** {@inheritDoc} */
    @Override
    public List<UUID> findRestoredItemIds(UUID accountId, String attemptId) {
        return transitions.findRestoredItemIds(accountId, attemptId);
    }
}
