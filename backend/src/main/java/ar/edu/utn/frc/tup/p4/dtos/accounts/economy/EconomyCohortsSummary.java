package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Cohorts covered by the platform totals.
 * @param withAccounts cohorts with at least one account, active or inactive (unenrolled or archived)
 */
public record EconomyCohortsSummary(@JsonProperty("with_accounts") long withAccounts) {
}
