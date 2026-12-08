package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;

import java.util.List;
import java.util.UUID;

/**
 * Outcome of an equip or unequip request: the instances that were transitioned
 * and the ones that were rejected. Partial operation, never all-or-nothing.
 * @param equipped identifiers of the instances that transitioned
 * @param rejected instances that could not be processed, each with its reason
 * @param reply ITEM_EQUIP_RESULT or ITEM_UNEQUIP_RESULT, built by the transaction
 *              service and written to the outbox by the command handler
 */
public record EquipResult(List<UUID> equipped, List<RejectedItem> rejected, OutboxMessage reply) {
}
