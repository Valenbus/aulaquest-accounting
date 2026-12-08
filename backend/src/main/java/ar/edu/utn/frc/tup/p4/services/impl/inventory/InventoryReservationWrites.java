package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.ItemNotAvailableException;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;

/** Writes reservation transitions inside the caller's transaction. */
@RequiredArgsConstructor
final class InventoryReservationWrites {
    /** Inventory persistence. */
    private final InventoryItemRepository itemRepository;
    /** Challenge transition history. */
    private final InventoryItemTransitionService transitions;

    List<ReservedItem> reserveItems(UUID accountId, String challengeId, List<UUID> itemInstanceIds) {
        requireAccountId(accountId);
        List<UUID> ids = itemInstanceIds == null ? List.of() : itemInstanceIds.stream().distinct().toList();
        List<InventoryItemEntity> validItems = new ArrayList<>();
        List<UUID> invalidIds = new ArrayList<>();
        for (UUID id : ids) {
            InventoryItemEntity item = itemRepository.lockById(id).orElse(null);
            if (item == null || !accountId.equals(item.getAccountId()) || item.getStatus() != ItemStatus.EQUIPPED) {
                invalidIds.add(id);
            } else {
                validItems.add(item);
            }
        }
        if (!invalidIds.isEmpty()) {
            throw new ItemNotAvailableException(invalidIds);
        }
        List<ReservedItem> reserved = new ArrayList<>();
        for (InventoryItemEntity item : validItems) {
            item.reserve(challengeId);
            transitions.recordReserved(item, challengeId);
            reserved.add(new ReservedItem(item.getId(), item.getItemEffect(), item.getMultiplier()));
        }
        return reserved;
    }

    List<UUID> releaseReservedItemsForChallenge(UUID accountId, String challengeId) {
        requireAccountId(accountId);
        List<InventoryItemEntity> reservedItems = itemRepository
                .lockByAccountIdAndReservedChallengeIdAndStatus(accountId, challengeId, ItemStatus.RESERVED);
        List<UUID> releasedIds = new ArrayList<>();
        for (InventoryItemEntity item : reservedItems) {
            item.restoreEquipment();
            transitions.recordReleased(item, challengeId);
            releasedIds.add(item.getId());
        }
        return releasedIds;
    }

    private static void requireAccountId(UUID accountId) {
        if (accountId == null) {
            throw new IllegalArgumentException("accountId is required");
        }
    }
}
