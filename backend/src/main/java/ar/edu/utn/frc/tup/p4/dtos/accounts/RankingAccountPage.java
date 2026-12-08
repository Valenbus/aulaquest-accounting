package ar.edu.utn.frc.tup.p4.dtos.accounts;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/** One page of active accounts used to calculate ranking tie-breakers. */
public record RankingAccountPage(List<RankingAccountSummary> content, int page, int size,
                                 @JsonProperty("has_next") boolean hasNext) {
}
