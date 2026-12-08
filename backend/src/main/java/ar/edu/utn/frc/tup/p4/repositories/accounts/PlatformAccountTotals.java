package ar.edu.utn.frc.tup.p4.repositories.accounts;

/**
 * Stored counters of every account of the platform, summed in one query.
 * @param cohortsWithAccounts distinct cohorts with at least one account, active or inactive
 * @param accounts the same sums as a cohort, over every account
 */
public record PlatformAccountTotals(long cohortsWithAccounts, CohortAccountTotals accounts) {
}
