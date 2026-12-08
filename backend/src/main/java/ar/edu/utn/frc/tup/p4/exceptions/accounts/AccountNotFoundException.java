package ar.edu.utn.frc.tup.p4.exceptions.accounts;

import java.util.Objects;
import java.util.UUID;

/** Canonical missing-account error shared by Accounting modules; independent of HTTP. */
public final class AccountNotFoundException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Available account identifier, or null for a student/cohort lookup. */
    private final UUID accountId;
    /** Available student identifier, or null for an account-id lookup. */
    private final String studentId;
    /** Available cohort identifier, or null for an account-id lookup. */
    private final String courseCohortId;

    /**
     * Creates an error for an account-id lookup.
     * @param missingAccountId account that could not be found
     */
    public AccountNotFoundException(UUID missingAccountId) {
        super("Account not found");
        this.accountId = Objects.requireNonNull(missingAccountId, "accountId");
        this.studentId = null;
        this.courseCohortId = null;
    }

    /**
     * Creates an error for a student/cohort lookup.
     * @param missingStudentId student identifier
     * @param missingCourseCohortId cohort identifier
     */
    public AccountNotFoundException(String missingStudentId, String missingCourseCohortId) {
        super("Account not found");
        this.accountId = null;
        this.studentId = Objects.requireNonNull(missingStudentId, "studentId");
        this.courseCohortId = Objects.requireNonNull(missingCourseCohortId, "courseCohortId");
    }

    /** @return account identifier, or null when unavailable */
    public UUID getAccountId() {
        return accountId;
    }

    /** @return student identifier, or null when unavailable */
    public String getStudentId() {
        return studentId;
    }

    /** @return cohort identifier, or null when unavailable */
    public String getCourseCohortId() {
        return courseCohortId;
    }
}
