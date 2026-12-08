package ar.edu.utn.frc.tup.p4.dtos.inventory;

import java.util.UUID;

/**
 * One item that an equip or unequip request could not process, with its reason.
 * @param itemInstanceId identifier of the rejected instance
 * @param reason why the instance was rejected
 */
public record RejectedItem(UUID itemInstanceId, ItemRejectionReason reason) {
}
