package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyItemsSummary;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only aggregates of one cohort for the economy dashboard. It is a cohort-wide read,
 * like the ranking: it never returns a student identity. Only the platform totals add cohorts
 * together, and they never return a per-student value either.
 * Every read is a single aggregate query, without locks.
 */
public interface CourseEconomyRepository {

    /**
     * Sums the stored counters of every account of the cohort.
     * @param cohortId external cohort identity
     * @return the totals, all zero when the cohort has no account
     */
    CohortAccountTotals sumAccounts(String cohortId);

    /**
     * Counts the item instances of the active accounts of the cohort by their state now. It is a
     * snapshot: no window applies.
     * @param cohortId external cohort identity
     * @return the counts, all zero when the cohort has no item
     */
    EconomyItemsSummary countItems(String cohortId);

    /**
     * Sums the coins and lives ledgers of the cohort inside a window.
     * A reversal counts on the side of the entry it reverses, on its own date.
     * @param cohortId external cohort identity
     * @param from inclusive lower bound, null to skip
     * @param to exclusive upper bound, null to skip
     * @return the totals, with a null day
     */
    CohortLedgerTotals sumLedgers(String cohortId, Instant from, Instant to);

    /**
     * Same sums as {@link #sumAccounts} over every cohort of the organization of the work, plus how
     * many cohorts have at least one account. It adds cohorts, never the accounts of one student.
     * An organization scope must be open: there is no platform-wide total.
     * @return the totals, all zero when there is no account
     */
    PlatformAccountTotals sumAllAccounts();

    /**
     * Same sums as {@link #sumLedgers} over every cohort of the organization of the work, which
     * must be open.
     * @param from inclusive lower bound, null to skip
     * @param to exclusive upper bound, null to skip
     * @return the totals, with a null day
     */
    CohortLedgerTotals sumAllLedgers(Instant from, Instant to);

    /**
     * Same sums as {@link #sumLedgers} over the entries of one account: the totals of one student
     * in one cohort, never mixing courses. The caller found the account by student and cohort.
     * @param accountId the account
     * @param from inclusive lower bound, null to skip
     * @param to exclusive upper bound, null to skip
     * @return the totals, with a null day
     */
    CohortLedgerTotals sumAccountLedgers(UUID accountId, Instant from, Instant to);

    /**
     * The account of one student in one cohort, inside the organization of the work when one is
     * open: one of another organization reads like one that does not exist.
     * @param cohortId external cohort identity
     * @param studentId external student identity
     * @return the account values, empty when there is none
     */
    Optional<StudentEconomyAccount> findStudentAccount(String cohortId, String studentId);

    /**
     * Same sums as {@link #sumLedgers}, one row per day with movements, oldest first.
     * @param cohortId external cohort identity
     * @param from inclusive lower bound, null to skip
     * @param to exclusive upper bound, null to skip
     * @return one row per day that has coins or lives movements
     */
    List<CohortLedgerTotals> sumLedgersPerDay(String cohortId, Instant from, Instant to);
}
