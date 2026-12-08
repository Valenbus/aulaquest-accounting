package ar.edu.utn.frc.tup.p4.dtos.accounts;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Fields needed from Courses' cohort membership response for an explicit user. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CourseMembershipResponse(@JsonProperty("course_cohort_id")
                                       @JsonAlias("courseCohortId") String courseCohortId,
                                       String role,
                                       @JsonProperty("can_read") @JsonAlias("canRead") Boolean canRead) {
}
