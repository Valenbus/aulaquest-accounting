package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * One page of the manual grants of the organization, newest first: one row per student.
 * @param content entries of the page
 * @param page zero-based page number
 * @param size requested page size
 * @param totalElements entries that match the filters
 * @param totalPages pages of that size
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public record CoinGrantEntriesPage(
        List<CoinGrantEntryResponse> content,
        int page,
        int size,
        @JsonProperty("total_elements") long totalElements,
        @JsonProperty("total_pages") int totalPages) {

    /**
     * Defensive copy of the content.
     * @param content entries of the page
     * @param page zero-based page number
     * @param size requested page size
     * @param totalElements entries that match the filters
     * @param totalPages pages of that size
     */
    public CoinGrantEntriesPage {
        content = List.copyOf(content);
    }
}
