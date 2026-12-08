package ar.edu.utn.frc.tup.p4.dtos.accounts;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Fields needed from Courses' cohort response for ranking authorization. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CourseCohortResponse(String id,
                                   String status,
                                   @JsonProperty("is_active") @JsonAlias("isActive") Boolean isActive) {
}
