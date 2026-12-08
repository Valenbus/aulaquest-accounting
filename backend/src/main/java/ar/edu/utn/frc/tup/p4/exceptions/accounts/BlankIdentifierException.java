package ar.edu.utn.frc.tup.p4.exceptions.accounts;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;

import java.util.ArrayList;
import java.util.List;

/**
 * A student or cohort identifier that is missing or blank. Over HTTP it is a
 * 400 with the same body as the inventory queries (INVALID_QUERY with
 * VALIDATION_REQUIRED per field), never the 500 of the catch-all (B5 of the
 * 2026-11-04 audit).
 * <p>It stays an {@link IllegalArgumentException} on purpose: the Kafka
 * readers that build an account key catch that type, and they must keep
 * treating a blank identifier as they did. Only this subtype is mapped to a
 * 400, not every IllegalArgumentException, which would hide internal bugs.
 */
public final class BlankIdentifierException extends IllegalArgumentException {

    /** Serialization version. */
    private static final long serialVersionUID = 1L;

    /** Name of the student identifier, as the HTTP routes call it. */
    public static final String STUDENT_ID = "studentId";

    /** Name of the cohort identifier, as the HTTP routes call it. */
    public static final String COURSE_ID = "courseId";

    @SuppressWarnings("serial") // List.copyOf is serializable
    private final List<FieldErrorDetail> fieldErrors;

    private BlankIdentifierException(String message, List<FieldErrorDetail> blankFields) {
        super(message);
        this.fieldErrors = List.copyOf(blankFields);
    }

    /**
     * Rejects an account key with a blank student, a blank cohort, or both.
     * @param studentId exact external student identifier
     * @param courseCohortId exact external cohort identifier
     * @return the error naming every blank identifier
     */
    public static BlankIdentifierException forAccount(String studentId, String courseCohortId) {
        List<FieldErrorDetail> missing = new ArrayList<>(2);
        if (isBlank(studentId)) {
            missing.add(FieldErrorDetail.of(STUDENT_ID, FieldErrorCode.VALIDATION_REQUIRED));
        }
        if (isBlank(courseCohortId)) {
            missing.add(FieldErrorDetail.of(COURSE_ID, FieldErrorCode.VALIDATION_REQUIRED));
        }
        return new BlankIdentifierException("Student and cohort identifiers are required", missing);
    }

    /** @return the error for a blank cohort identifier */
    public static BlankIdentifierException forCohort() {
        return new BlankIdentifierException("Cohort identifier is required",
                List.of(FieldErrorDetail.of(COURSE_ID, FieldErrorCode.VALIDATION_REQUIRED)));
    }

    /**
     * @param value an external identifier
     * @return whether it is missing or only whitespace
     */
    public static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** @return the blank identifiers, never the values sent */
    public List<FieldErrorDetail> getFieldErrors() {
        return fieldErrors;
    }
}
