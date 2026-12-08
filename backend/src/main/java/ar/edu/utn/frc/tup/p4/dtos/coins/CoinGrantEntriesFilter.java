package ar.edu.utn.frc.tup.p4.dtos.coins;

import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.web.bind.annotation.BindParam;

/**
 * Optional query filters of the manual grants of the organization, as they arrive. They are
 * validated by {@link CoinGrantEntriesQuery#of}.
 * @param courseId one cohort; all when absent
 * @param requestedBy person who made the grant (UUID); anyone when absent
 * @param studentId one student; all when absent
 * @param operation CREDIT or DEBIT; both when absent
 * @param voided true for voided grants, false for those in force; both when absent
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public record CoinGrantEntriesFilter(
        @BindParam("course_id") @Parameter(name = "course_id", description = "One cohort") String courseId,
        @BindParam("requested_by") @Parameter(name = "requested_by", description = "Person who made the grant (UUID)")
        String requestedBy,
        @BindParam("student_id") @Parameter(name = "student_id", description = "One student") String studentId,
        @Parameter(description = "CREDIT or DEBIT") String operation,
        @Parameter(description = "true for voided grants, false for those in force") Boolean voided) {

    /** No filter: every grant of the organization. */
    public static final CoinGrantEntriesFilter NONE = new CoinGrantEntriesFilter(null, null, null, null, null);
}
