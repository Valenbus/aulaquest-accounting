package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/**
 * Economy of every cohort of the organization of the request, aggregated only: no student and no
 * cohort identity, and no platform-wide total. Every total is the exact sum of those cohort
 * summaries with the same window; the averages are calculated over every active account of the
 * organization, not averaged across cohorts.
 * @param generatedAt when the values were read
 * @param from inclusive window lower bound applied to the ledger values, null when not filtered
 * @param to exclusive window upper bound applied to the ledger values, null when not filtered
 * @param status NO_DATA when the organization has no account
 * @param cohorts how many cohorts of the organization the totals cover
 * @param accounts total and active accounts
 * @param coins coins totals
 * @param lives lives totals
 */
public record PlatformEconomySummaryResponse(
        @JsonProperty("generated_at") Instant generatedAt,
        Instant from,
        Instant to,
        EconomyStatus status,
        EconomyCohortsSummary cohorts,
        EconomyAccountsSummary accounts,
        EconomyCoinsSummary coins,
        EconomyLivesSummary lives) {
}
