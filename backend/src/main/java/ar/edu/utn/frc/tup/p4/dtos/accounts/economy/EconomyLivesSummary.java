package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;

/**
 * Lives of the cohort.
 * @param lostTotal challenge losses inside the window minus the losses reversed
 * @param studentsWithoutLives active accounts with no current life, now
 * @param averagePerStudent currentLives average of the active accounts, null without any
 */
public record EconomyLivesSummary(
        @JsonProperty("lost_total") long lostTotal,
        @JsonProperty("students_without_lives") long studentsWithoutLives,
        @JsonProperty("average_per_student") BigDecimal averagePerStudent) {
}
