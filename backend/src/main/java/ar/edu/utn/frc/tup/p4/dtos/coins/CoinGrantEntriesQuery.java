package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Paging, window and filters of the manual grants of the organization. Every filter is optional
 * and they add up. Page, size and window follow the rules of the student histories.
 * @param page zero-based page number
 * @param size page size, up to {@link LedgerHistoryQuery#MAX_PAGE_SIZE}
 * @param from inclusive lower bound, null when not filtered
 * @param to exclusive upper bound, null when not filtered
 * @param courseId one cohort, null for every cohort of the organization
 * @param requestedBy person who made the grant, null for anyone
 * @param studentId one student, null for every student
 * @param operation CREDIT or DEBIT, null for both
 * @param voided true for voided entries, false for those in force, null for both
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record CoinGrantEntriesQuery(int page, int size, Instant from, Instant to, String courseId,
                                    String requestedBy, String studentId, CoinGrantOperation operation,
                                    Boolean voided) {

    /** Longest external identifier: the CHAR(36) of the columns. */
    private static final int IDENTIFIER_LENGTH = 36;

    /**
     * Validates paging and window with the rules of the student histories.
     * @throws InvalidHistoryQueryException on an invalid page, size or window
     */
    public CoinGrantEntriesQuery {
        new LedgerHistoryQuery(page, size, from, to);
    }

    /**
     * Query from the request parameters.
     * @param page zero-based page number
     * @param size page size
     * @param from inclusive lower bound, null when not filtered
     * @param to exclusive upper bound, null when not filtered
     * @param filter course, person, student, operation and void state, each one optional
     * @return the query
     * @throws InvalidHistoryQueryException on an invalid value or paging
     */
    public static CoinGrantEntriesQuery of(int page, int size, ZonedDateTime from, ZonedDateTime to,
                                           CoinGrantEntriesFilter filter) {
        return new CoinGrantEntriesQuery(page, size, from == null ? null : from.toInstant(),
                to == null ? null : to.toInstant(), identifier(filter.courseId(), "course_id"),
                person(filter.requestedBy()), identifier(filter.studentId(), "student_id"),
                operation(filter.operation()), filter.voided());
    }

    private static String identifier(String value, String field) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.length() > IDENTIFIER_LENGTH) {
            throw invalid(field);
        }
        return trimmed;
    }

    // Who made a grant is a person: a UUID, in its canonical text, as the ledger keeps it.
    private static String person(String value) {
        if (value == null) {
            return null;
        }
        return canonicalUuid(value.trim()).orElseThrow(() -> invalid("requested_by"));
    }

    private static Optional<String> canonicalUuid(String value) {
        try {
            return Optional.of(UUID.fromString(value).toString());
        } catch (IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }

    private static CoinGrantOperation operation(String value) {
        if (value == null) {
            return null;
        }
        String name = value.trim().toUpperCase(Locale.ROOT);
        for (CoinGrantOperation operation : CoinGrantOperation.values()) {
            if (operation.name().equals(name)) {
                return operation;
            }
        }
        throw invalid("operation");
    }

    private static InvalidHistoryQueryException invalid(String field) {
        return new InvalidHistoryQueryException("Unknown or invalid value of " + field,
                FieldErrorDetail.of(field, FieldErrorCode.VALIDATION_INVALID_VALUE));
    }
}
