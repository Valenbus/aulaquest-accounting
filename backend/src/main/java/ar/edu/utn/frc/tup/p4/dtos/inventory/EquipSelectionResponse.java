package ar.edu.utn.frc.tup.p4.dtos.inventory;

import java.util.List;
import java.util.UUID;

/**
 * Result of confirming a selection. {@code equipped} is the state the account
 * ended in, not only what this request turned on, so the caller renders the
 * screen with it; {@code items} is the same set with the row of each one, and
 * {@code unequipped} is what this request turned off.
 * @param equipped every instance that is EQUIPPED now
 * @param items every instance that is EQUIPPED now, with its row
 * @param unequipped instances this request unequipped
 * @param rejected selected instances that could not be equipped
 */
@SuppressWarnings("PMD.CommentSize")
public record EquipSelectionResponse(List<UUID> equipped, List<EquipSelectionItem> items,
                                     List<UUID> unequipped, List<RejectedItemView> rejected) {
}
