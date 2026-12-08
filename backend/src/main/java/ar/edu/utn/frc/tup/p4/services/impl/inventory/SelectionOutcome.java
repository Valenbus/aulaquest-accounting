package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.RejectedItem;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** Accumulates one equipment selection while preserving incumbents in each row. */
final class SelectionOutcome {

    /** Items left equipped after applying the selection. */
    private final List<EquipSelectionItem> equipped = new ArrayList<>();
    /** Items unequipped by this selection. */
    private final List<UUID> unequipped = new ArrayList<>();
    /** Requested items that could not be equipped in the requested row. */
    private final List<RejectedItem> rejected = new ArrayList<>();
    /** Instance that owns each effect and row in the resulting selection. */
    private final Map<EffectInRow, UUID> occupied = new HashMap<>();
    /** Number of AVAILABLE instances moved to EQUIPPED. */
    private int newlyEquipped;
    /** Checks whether the purchase behind an item was confirmed. */
    private final Predicate<InventoryItemEntity> purchaseConfirmed;
    /** Instant of the request: a time based item that ended by then is not equipped. */
    private final Instant now;

    SelectionOutcome(List<InventoryItemEntity> items, Map<UUID, EquipmentRow> selected,
                     Predicate<InventoryItemEntity> paid, Instant requestTime) {
        this.purchaseConfirmed = paid;
        this.now = requestTime;
        claimReserved(items);
        claimStayers(items, selected);
        claimBlockedMoverSources(items, selected);
        claimMoverDestinations(items, selected);
    }

    // An item in use goes back to its row: nothing else takes its effect there.
    // Listed or omitted, it keeps the row it goes back to when the attempt ends.
    private void claimReserved(List<InventoryItemEntity> items) {
        for (InventoryItemEntity item : items) {
            if (item.getStatus() == ItemStatus.RESERVED && item.getEquippedRow() != null) {
                claim(item, item.getEquippedRow());
            }
        }
    }

    private void claimStayers(List<InventoryItemEntity> items, Map<UUID, EquipmentRow> selected) {
        // A selected item that stays in its current row keeps its place. If a
        // requested row is invalid, the item stays in its current row too.
        for (InventoryItemEntity item : items) {
            EquipmentRow requested = selected.get(item.getId());
            if (staysInRow(item, requested)) {
                claim(item, item.getEquippedRow());
            }
        }
    }

    private void claimBlockedMoverSources(List<InventoryItemEntity> items, Map<UUID, EquipmentRow> selected) {
        // A move blocked by an incumbent keeps its source before another move
        // or a newly equipped instance can take that row.
        for (InventoryItemEntity item : items) {
            EquipmentRow requested = selected.get(item.getId());
            if (isMover(item, requested) && isOccupied(item, requested)) {
                claim(item, item.getEquippedRow());
            }
        }
    }

    private void claimMoverDestinations(List<InventoryItemEntity> items, Map<UUID, EquipmentRow> selected) {
        // Moves compete after incumbents, before newly equipped instances.
        for (InventoryItemEntity item : items) {
            EquipmentRow requested = selected.get(item.getId());
            if (isMover(item, requested) && !claim(item, requested)) {
                claim(item, item.getEquippedRow());
            }
        }
    }

    private static boolean staysInRow(InventoryItemEntity item, EquipmentRow requested) {
        return item.getStatus() == ItemStatus.EQUIPPED && requested != null
                && effectiveRow(item, requested) == item.getEquippedRow();
    }

    private static boolean isMover(InventoryItemEntity item, EquipmentRow requested) {
        return item.getStatus() == ItemStatus.EQUIPPED && requested != null
                && effectiveRow(item, requested) != item.getEquippedRow();
    }

    private boolean isOccupied(InventoryItemEntity item, EquipmentRow row) {
        return occupied.containsKey(new EffectInRow(item.getItemEffect(), row));
    }

    private static EquipmentRow effectiveRow(InventoryItemEntity item, EquipmentRow requested) {
        return requested.admits(item.getApplicableChallengeScope()) ? requested : item.getEquippedRow();
    }

    boolean claim(InventoryItemEntity item, EquipmentRow row) {
        UUID holder = occupied.putIfAbsent(new EffectInRow(item.getItemEffect(), row), item.getId());
        return holder == null || holder.equals(item.getId());
    }

    void apply(InventoryItemEntity item, EquipmentRow row) {
        if (item.getStatus() == ItemStatus.EQUIPPED) {
            applyToEquipped(item, row);
            return;
        }
        applyToOther(item, row);
    }

    private void applyToOther(InventoryItemEntity item, EquipmentRow row) {
        if (leavesAsItIs(item, row)) {
            return;
        }
        if (item.getStatus() == ItemStatus.AVAILABLE) {
            if (!row.admits(item.getApplicableChallengeScope())) {
                reject(item, ItemRejectionReason.ROW_NOT_ALLOWED);
                return;
            }
            if (item.isExpiredAt(now)) {
                reject(item, ItemRejectionReason.ITEM_EXPIRED);
                return;
            }
            if (!purchaseConfirmed.test(item)) {
                reject(item, ItemRejectionReason.PURCHASE_NOT_CONFIRMED);
                return;
            }
            if (!claim(item, row)) {
                reject(item, ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW);
                return;
            }
            equip(item, row);
        } else {
            // RESERVED, CONSUMED or REVOKED are unaffected by this selection.
            reject(item, ItemRejectionReason.ITEM_NOT_AVAILABLE);
        }
    }

    // Whether a selection leaves an item that is not EQUIPPED as it is: one it
    // omits, or one RESERVED and listed in its own row, so it is not taken for
    // one the student took out of the backpack. A RESERVED item omitted keeps
    // its row too.
    private static boolean leavesAsItIs(InventoryItemEntity item, EquipmentRow row) {
        return row == null || item.getStatus() == ItemStatus.RESERVED && row == item.getEquippedRow();
    }

    void applyToEquipped(InventoryItemEntity item, EquipmentRow requested) {
        if (requested == null) {
            unequip(item);
            return;
        }
        EquipmentRow destination = effectiveRow(item, requested);
        if (!claim(item, destination)) {
            reject(item, ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW);
            if (claim(item, item.getEquippedRow())) {
                equipped.add(new EquipSelectionItem(item.getId(), item.getEquippedRow()));
            } else {
                // A legacy duplicate may already occupy the original row too.
                unequip(item);
            }
            return;
        }
        if (destination == requested) {
            item.moveTo(requested);
        } else {
            reject(item, ItemRejectionReason.ROW_NOT_ALLOWED);
        }
        equipped.add(new EquipSelectionItem(item.getId(), item.getEquippedRow()));
    }

    void equip(InventoryItemEntity item, EquipmentRow row) {
        item.equip(row, now);
        equipped.add(new EquipSelectionItem(item.getId(), row));
        newlyEquipped++;
    }

    void unequip(InventoryItemEntity item) {
        item.unequip();
        unequipped.add(item.getId());
    }

    void reject(InventoryItemEntity item, ItemRejectionReason reason) {
        reject(item.getId(), reason);
    }

    void reject(UUID itemId, ItemRejectionReason reason) {
        rejected.add(new RejectedItem(itemId, reason));
    }

    int equippedCount() {
        return equipped.size();
    }

    int newlyEquippedCount() {
        return newlyEquipped;
    }

    int unequippedCount() {
        return unequipped.size();
    }

    int rejectedCount() {
        return rejected.size();
    }

    EquipSelectionResult result(UUID accountId) {
        return new EquipSelectionResult(accountId, List.copyOf(equipped), List.copyOf(unequipped),
                List.copyOf(rejected));
    }
}
