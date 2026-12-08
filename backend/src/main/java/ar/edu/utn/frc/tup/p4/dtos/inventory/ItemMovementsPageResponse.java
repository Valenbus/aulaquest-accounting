package ar.edu.utn.frc.tup.p4.dtos.inventory;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * One page of the item ledger, newest first, with the same envelope as the
 * coins and lives histories.
 * @param content the movements of this page
 * @param page zero-based number of this page
 * @param size requested page size
 * @param totalElements how many movements match the filters
 * @param totalPages how many pages they make at this size
 */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public record ItemMovementsPageResponse(
        List<ItemMovementEntryResponse> content,
        int page,
        int size,
        @JsonProperty("total_elements") long totalElements,
        @JsonProperty("total_pages") int totalPages) {
}
