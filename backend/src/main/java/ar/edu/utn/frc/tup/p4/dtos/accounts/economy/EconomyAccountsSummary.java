package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

/**
 * Accounts of the cohort.
 * @param total every account, active and inactive (unenrolled or archived)
 * @param active accounts the averages are calculated on
 */
public record EconomyAccountsSummary(long total, long active) {
}
