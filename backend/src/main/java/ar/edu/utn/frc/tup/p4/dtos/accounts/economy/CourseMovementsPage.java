package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * One page of the movements of a cohort, newest first.
 * @param content movements of the page
 * @param page zero-based page number
 * @param size requested page size
 * @param totalElements movements that match the filters
 * @param totalPages pages of that size
 */
public record CourseMovementsPage(
        List<CourseMovementEntry> content,
        int page,
        int size,
        @JsonProperty("total_elements") long totalElements,
        @JsonProperty("total_pages") int totalPages) {

    /**
     * Defensive copy of the content.
     * @param content movements of the page
     * @param page zero-based page number
     * @param size requested page size
     * @param totalElements movements that match the filters
     * @param totalPages pages of that size
     */
    public CourseMovementsPage {
        content = List.copyOf(content);
    }
}
