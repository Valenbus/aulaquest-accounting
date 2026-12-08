package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InvalidInventoryQueryException;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;

import java.time.Instant;
import java.util.List;

/**
 * Paging and window of the item movement history, with the same rules as the
 * coins and lives histories: from inclusive, to exclusive, never empty.
 * @param page zero-based page number
 * @param size page size, from 1 to InventoryQueryService.MAX_PAGE_SIZE
 * @param from inclusive lower bound, or null
 * @param to exclusive upper bound, or null
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle requires one @param per component
public record ItemMovementsQuery(int page, int size, Instant from, Instant to) {

    /**
     * Validates the paging and the window.
     * @param page zero-based page number
     * @param size page size
     * @param from inclusive lower bound, or null
     * @param to exclusive upper bound, or null
     * @throws InvalidInventoryQueryException if the page, the size or the window are invalid
     */
    public ItemMovementsQuery {
        if (page < 0) {
            throw invalid("Page cannot be negative", FieldErrorDetail.outOfRange("page", 0, null));
        }
        if (size < 1 || size > InventoryQueryService.MAX_PAGE_SIZE) {
            throw invalid("Page size must be between 1 and " + InventoryQueryService.MAX_PAGE_SIZE,
                    FieldErrorDetail.outOfRange("size", 1, InventoryQueryService.MAX_PAGE_SIZE));
        }
        if (from != null && to != null && !from.isBefore(to)) {
            throw invalid("Time window is inverted or empty",
                    FieldErrorDetail.of("from", FieldErrorCode.ACCOUNTING_TIME_WINDOW_INVALID));
        }
    }

    private static InvalidInventoryQueryException invalid(String message, FieldErrorDetail detail) {
        return new InvalidInventoryQueryException(message, List.of(detail));
    }
}
