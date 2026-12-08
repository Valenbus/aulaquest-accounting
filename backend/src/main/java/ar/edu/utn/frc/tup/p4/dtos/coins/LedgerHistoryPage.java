package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * HTTP response of one history page, in the agreed paging format.
 * @param content rows of the requested page, newest first
 * @param page zero-based page number
 * @param size requested page size
 * @param totalElements total rows matching the filters, across all pages
 * @param totalPages total pages for the requested size
 */
public record LedgerHistoryPage(
        List<LedgerEntryView> content,
        int page,
        int size,
        @JsonProperty("total_elements") long totalElements,
        @JsonProperty("total_pages") int totalPages) {

    /**
     * Builds a concrete page from repository rows and the estimated total.
     * @param rows page rows returned by the query
     * @param query validated query that produced the page
     * @param total total matching rows across all pages
     * @return ready-to-serialize page
     */
    public static LedgerHistoryPage of(List<LedgerEntryView> rows, LedgerHistoryQuery query, long total) {
        int totalPages = total == 0 ? 0 : (int) Math.ceil(total / (double) query.size());
        return new LedgerHistoryPage(List.copyOf(rows), query.page(), query.size(), total, totalPages);
    }

    /**
     * Builds an empty page: an existing account with no rows for the query.
     * An account that does not exist is an error, never this page.
     * @param query validated query that produced no content
     * @return page with no rows and no total
     */
    public static LedgerHistoryPage empty(LedgerHistoryQuery query) {
        return new LedgerHistoryPage(List.of(), query.page(), query.size(), 0L, 0);
    }
}
