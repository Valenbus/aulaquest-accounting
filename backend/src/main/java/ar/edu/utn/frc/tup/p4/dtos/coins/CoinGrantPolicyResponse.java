package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

/**
 * What the caller may do in this cohort, so the front shows only that without copying the
 * configuration. The backend decides anyway.
 * @param allowedTargets kinds of recipient selection in force
 * @param debitEnabled whether coins may also be taken away
 * @param maxAmount limit of one adjustment for each student, the one in force in the organization
 * @param maxStudents limit of students per operation, null without a limit
 * @param concepts reasons the front may offer
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public record CoinGrantPolicyResponse(
        @JsonProperty("allowed_targets") Set<CoinGrantTarget> allowedTargets,
        @JsonProperty("debit_enabled") boolean debitEnabled,
        @JsonProperty("max_amount") BigDecimal maxAmount,
        @JsonProperty("max_students") Integer maxStudents,
        List<CoinGrantConceptResponse> concepts) {
}
