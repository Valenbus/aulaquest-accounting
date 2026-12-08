package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;

import java.time.Instant;

/**
 * Internal history paging and time window.
 * @param page zero-based page number
 * @param size page size, bounded by the documented maximum
 * @param from inclusive lower bound of the window, null when not filtered
 * @param to exclusive upper bound of the window, null when not filtered
 */
public record LedgerHistoryQuery(int page, int size, Instant from, Instant to) {

    /** Maximum page size allowed by the module, documented as a local decision. */
    public static final int MAX_PAGE_SIZE = 100;
    /** Default page size used when the client does not send one. */
    public static final int DEFAULT_PAGE_SIZE = 20;
    /** Smallest accepted page size. */
    private static final int MIN_PAGE_SIZE = 1;

    /**
     * Validates paging and window bounds.
     * @param page zero-based page number
     * @param size page size
     * @param from inclusive lower bound of the window, null when not filtered
     * @param to exclusive upper bound of the window, null when not filtered
     * @throws InvalidHistoryQueryException on an invalid page, size or window
     */
    public LedgerHistoryQuery {
        if (page < 0) {
            throw new InvalidHistoryQueryException("Page cannot be negative",
                    FieldErrorDetail.outOfRange("page", 0, null));
        }
        if (size < MIN_PAGE_SIZE) {
            throw new InvalidHistoryQueryException("Page size must be at least " + MIN_PAGE_SIZE,
                    FieldErrorDetail.outOfRange("size", MIN_PAGE_SIZE, MAX_PAGE_SIZE));
        }
        if (size > MAX_PAGE_SIZE) {
            throw new InvalidHistoryQueryException("Page size exceeds the maximum of " + MAX_PAGE_SIZE,
                    FieldErrorDetail.outOfRange("size", MIN_PAGE_SIZE, MAX_PAGE_SIZE));
        }
        if (from != null && to != null && !from.isBefore(to)) {
            throw new InvalidHistoryQueryException("Time window is inverted or empty",
                    FieldErrorDetail.of("from", FieldErrorCode.ACCOUNTING_TIME_WINDOW_INVALID));
        }
    }
}
