package ar.edu.utn.frc.tup.p4.repositories.inventory;

import java.util.List;

/**
 * One page of the item history, independent of any persistence framework.
 * @param content the rows of the requested page, newest first
 * @param totalElements how many rows the whole history has
 */
public record InventoryHistoryPage(List<InventoryItemHistoryView> content, long totalElements) {
}
