package ar.edu.utn.frc.tup.p4.dtos.inventory;

import java.util.List;

/**
 * What a student has: the items in any state, newest first. An account without
 * items gives an empty list, never an error. It carries no student identifier.
 * @param items the items of the account
 */
public record InventoryResponse(List<InventoryItemResponse> items) {
}
