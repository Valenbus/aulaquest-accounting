package ar.edu.utn.frc.tup.p4.dtos.inventory;

import java.util.List;
import java.util.UUID;

/**
 * Outcome of replacing the equipped set inside the transaction, before it is
 * mapped to the HTTP body. Partial operation, like {@link EquipResult}.
 * @param accountId account that was changed, for the audit line
 * @param equipped every instance that is EQUIPPED now, with its row
 * @param unequipped instances this request unequipped
 * @param rejected selected instances that could not be equipped
 */
public record EquipSelectionResult(UUID accountId, List<EquipSelectionItem> equipped, List<UUID> unequipped,
                                   List<RejectedItem> rejected) {
}
