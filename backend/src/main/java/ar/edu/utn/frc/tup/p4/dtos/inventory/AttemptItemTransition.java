package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import java.time.Instant;
import java.util.UUID;

/**
 * Item transition of an attempt, with the item copy taken at purchase.
 *
 * @param itemId item
 * @param transitionType kind
 * @param chargeSpent charge spent
 * @param remainingUsesAfter charges left
 * @param resultRevision rectification revision
 * @param createdDatetime creation instant
 * @param itemName name
 * @param itemType type
 * @param itemEffect effect
 * @param iconShape shape
 * @param iconVariant variant
 * @param maxCharges ceiling
 */
@SuppressWarnings("PMD.CommentSize")
public record AttemptItemTransition(
        UUID itemId,
        ItemTransitionType transitionType,
        boolean chargeSpent,
        Integer remainingUsesAfter,
        Integer resultRevision,
        Instant createdDatetime,
        String itemName,
        String itemType,
        String itemEffect,
        Integer iconShape,
        String iconVariant,
        Integer maxCharges) {
}
