package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;

/**
 * Economy of one cohort per period, oldest first. Every period between the first and the
 * last one with movements is present: a period without movements is a real zero.
 * @param courseId requested cohort
 * @param generatedAt when the values were read
 * @param granularity size of each period
 * @param from inclusive window lower bound, null when not filtered
 * @param to exclusive window upper bound, null when not filtered
 * @param status NO_DATA when the window has no movement, with no points
 * @param points one per period
 */
public record CourseEconomyTimelineResponse(
        @JsonProperty("course_id") String courseId,
        @JsonProperty("generated_at") Instant generatedAt,
        EconomyGranularity granularity,
        Instant from,
        Instant to,
        EconomyStatus status,
        List<EconomyTimelinePoint> points) {
}
