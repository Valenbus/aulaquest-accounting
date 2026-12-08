package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * One page of the coins of the accounts of a cohort, ordered by student.
 * @param content accounts of the page
 * @param page zero-based page number
 * @param size requested page size
 * @param totalElements accounts that match the filters
 * @param totalPages pages of that size
 */
public record CourseBalancesPage(
        List<CourseBalanceResponse> content,
        int page,
        int size,
        @JsonProperty("total_elements") long totalElements,
        @JsonProperty("total_pages") int totalPages) {

    /**
     * Defensive copy of the content.
     * @param content accounts of the page
     * @param page zero-based page number
     * @param size requested page size
     * @param totalElements accounts that match the filters
     * @param totalPages pages of that size
     */
    public CourseBalancesPage {
        content = List.copyOf(content);
    }
}
