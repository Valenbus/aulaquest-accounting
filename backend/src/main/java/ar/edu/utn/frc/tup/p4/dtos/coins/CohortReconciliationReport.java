package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;

/**
 * Aggregated outcome of reconciling every account of one cohort.
 * @param courseCohortId external cohort identifier that was reconciled
 * @param results diagnostics for every account that could be verified
 * @param failures accounts that could not be verified, with a short reason
 * @param checkedAt instant when the batch finished
 */
public record CohortReconciliationReport(
        @JsonProperty("course_cohort_id") String courseCohortId,
        List<AccountReconciliationResult> results,
        List<AccountReconciliationFailure> failures,
        @JsonProperty("checked_at") Instant checkedAt) {

    /**
     * Copies the given lists so the report cannot be mutated after it is built.
     * @param courseCohortId external cohort identifier that was reconciled
     * @param results diagnostics for every account that could be verified
     * @param failures accounts that could not be verified, with a short reason
     * @param checkedAt instant when the batch finished
     */
    public CohortReconciliationReport {
        results = List.copyOf(results);
        failures = List.copyOf(failures);
    }
}
