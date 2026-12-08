package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementsPageResponse;

import java.time.Instant;

/**
 * Movement history of the item ledger (inventory_item_transitions), with the
 * same shape as the coins and lives histories. The route checks the
 * permission; each method requires an identified caller before it reads
 * anything. Reads take no lock and never write.
 */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public interface ItemMovementsService {

    /**
     * Returns a page of the authenticated student's item movements. An
     * account that does not exist yet is an error, never an empty page.
     * @param courseId external cohort identifier
     * @param page zero-based page number
     * @param size page size, from 1 to {@link InventoryQueryService#MAX_PAGE_SIZE}
     * @param from inclusive lower bound, or null
     * @param to exclusive upper bound, or null
     * @return the page, newest first
     */
    ItemMovementsPageResponse getMyItemMovements(String courseId, int page, int size, Instant from, Instant to);

    /**
     * Returns a page of one student's item movements; administrators only.
     * @param studentId external student identifier
     * @param courseId external cohort identifier
     * @param page zero-based page number
     * @param size page size, from 1 to {@link InventoryQueryService#MAX_PAGE_SIZE}
     * @param from inclusive lower bound, or null
     * @param to exclusive upper bound, or null
     * @return the page, newest first
     */
    ItemMovementsPageResponse getItemMovements(String studentId, String courseId, int page, int size,
                                               Instant from, Instant to);
}
