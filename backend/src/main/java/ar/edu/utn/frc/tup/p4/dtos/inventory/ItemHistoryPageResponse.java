package ar.edu.utn.frc.tup.p4.dtos.inventory;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * One page of the item history, newest first.
 * @param content the entries of this page
 * @param page zero-based number of this page
 * @param size requested page size
 * @param totalElements how many entries the whole history has
 * @param totalPages how many pages the whole history has at this size
 */
public record ItemHistoryPageResponse(
        List<ItemHistoryEntryResponse> content,
        int page,
        int size,
        @JsonProperty("total_elements") long totalElements,
        @JsonProperty("total_pages") int totalPages) {
}
