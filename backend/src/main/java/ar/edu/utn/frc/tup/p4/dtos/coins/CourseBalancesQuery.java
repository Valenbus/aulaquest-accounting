package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Paging and filters of the coins of the accounts of a cohort.
 * @param page zero-based page number
 * @param size page size, from 1 to {@link #MAX_SIZE}
 * @param studentIds students to list; empty for every student
 * @param status ACTIVE or INACTIVE accounts
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public record CourseBalancesQuery(int page, int size, Set<String> studentIds, CourseBalanceStatus status) {

    /** Largest page and most students one request may name: a panel lists a whole cohort at once. */
    public static final int MAX_SIZE = 100;
    /** Longest external identifier: the CHAR(36) of the columns. */
    private static final int IDENTIFIER_LENGTH = 36;
    /** Field of the size, as the request names it. */
    private static final String SIZE = "size";
    /** Field of the students, as the request names it. */
    private static final String STUDENT_ID = "student_id";

    /**
     * Validates paging and copies the students.
     * @throws InvalidHistoryQueryException on an invalid page or size
     */
    public CourseBalancesQuery {
        if (page < 0) {
            throw new InvalidHistoryQueryException("Page must not be negative",
                    FieldErrorDetail.of("page", FieldErrorCode.VALIDATION_INVALID_VALUE));
        }
        if (size < 1 || size > MAX_SIZE) {
            throw new InvalidHistoryQueryException("Page size out of range",
                    FieldErrorDetail.outOfRange(SIZE, 1, MAX_SIZE));
        }
        studentIds = Set.copyOf(studentIds);
    }

    /**
     * Query from the request parameters.
     * @param page zero-based page number
     * @param size page size
     * @param studentIds external student identifiers, null or empty for all
     * @param status ACTIVE or INACTIVE, null for ACTIVE
     * @return the query
     * @throws InvalidHistoryQueryException on an invalid value or paging
     */
    public static CourseBalancesQuery of(int page, int size, List<String> studentIds, String status) {
        Set<String> students = new LinkedHashSet<>();
        for (String value : studentIds == null ? List.<String>of() : studentIds) {
            if (value == null || value.isBlank() || value.trim().length() > IDENTIFIER_LENGTH) {
                throw invalid(STUDENT_ID);
            }
            students.add(value.trim());
        }
        if (students.size() > MAX_SIZE) {
            throw new InvalidHistoryQueryException("Too many students in one request",
                    FieldErrorDetail.outOfRange(STUDENT_ID, 1, MAX_SIZE));
        }
        return new CourseBalancesQuery(page, size, students, status(status));
    }

    private static CourseBalanceStatus status(String value) {
        if (value == null) {
            return CourseBalanceStatus.ACTIVE;
        }
        String name = value.trim().toUpperCase(Locale.ROOT);
        for (CourseBalanceStatus status : CourseBalanceStatus.values()) {
            if (status.name().equals(name)) {
                return status;
            }
        }
        throw invalid("status");
    }

    private static InvalidHistoryQueryException invalid(String field) {
        return new InvalidHistoryQueryException("Unknown or invalid value of " + field,
                FieldErrorDetail.of(field, FieldErrorCode.VALIDATION_INVALID_VALUE));
    }
}
