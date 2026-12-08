package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

/**
 * Whether the economy of a cohort has data to show. In the summary NO_DATA means the cohort has no
 * account (in the platform summary, that no cohort has one); in the timeline, that the window has
 * no movement.
 */
public enum EconomyStatus {
    /** There is data: every value that can be calculated is filled. */
    AVAILABLE,
    /** There is no data yet: a value that cannot be calculated is null, never zero. */
    NO_DATA
}
