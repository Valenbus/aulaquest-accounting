package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

/**
 * What an admin may do by hand in the organization, so the front shows the button before a cohort
 * is chosen. The same configuration as the policy of a cohort, plus whether the person may void.
 * @param allowedTargets kinds of recipient selection in force
 * @param debitEnabled whether coins may also be taken away
 * @param maxAmount limit of one adjustment for each student, the one in force in the organization
 * @param maxStudents limit of students per operation, null without a limit
 * @param concepts reasons the front may offer
 * @param canVoid whether the person may void a grant
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record CoinGrantOrganizationPolicyResponse(
        @JsonProperty("allowed_targets") Set<CoinGrantTarget> allowedTargets,
        @JsonProperty("debit_enabled") boolean debitEnabled,
        @JsonProperty("max_amount") BigDecimal maxAmount,
        @JsonProperty("max_students") Integer maxStudents,
        List<CoinGrantConceptResponse> concepts,
        @JsonProperty("can_void") boolean canVoid) {
}
