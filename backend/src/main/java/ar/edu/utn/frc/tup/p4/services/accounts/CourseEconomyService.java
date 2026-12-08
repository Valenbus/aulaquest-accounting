package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseEconomyTimelineResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyGranularity;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyWindow;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.PlatformEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.StudentEconomySummaryResponse;

/**
 * Economy dashboard of one cohort (tpi-accounting#373) and of every cohort of the organization
 * of the request (#374). The summaries and the timeline are aggregates only, never an identity;
 * the movements of a cohort list each entry with its student, like the ranking, and never add
 * amounts. A cohort is callable by ADMIN, or by a PROFESSOR or GESTOR assigned to it in Courses;
 * the organization total, by ADMIN only. Everything here only reads.
 */
public interface CourseEconomyService {

    /**
     * Movements of every account of the cohort, newest first: the coins and lives entries and the
     * item history, each one as the history of its student returns it.
     * @param courseCohortId external cohort
     * @param query paging, window and filters
     * @return the page, empty when nothing matches
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if access is not verified
     */
    CourseMovementsPage movements(String courseCohortId, CourseMovementsQuery query);

    /**
     * Totals of the cohort: accounts, coins and lives.
     * @param courseCohortId external cohort
     * @param window bounds applied to the ledger values (earned, spent, lives lost)
     * @return the summary, NO_DATA when the cohort has no account
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if access is not verified
     */
    CourseEconomySummaryResponse summary(String courseCohortId, EconomyWindow window);

    /**
     * Totals of one student of the cohort, with the same staff access as the movements of the
     * cohort, which already list that student's entries.
     * @param courseCohortId external cohort
     * @param studentId external student
     * @param window bounds applied to the ledger values (earned, spent, lives lost)
     * @return the totals of the student
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if access is not verified
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException if the student has no
     *         account in the cohort
     */
    StudentEconomySummaryResponse studentSummary(String courseCohortId, String studentId, EconomyWindow window);

    /**
     * Ledger movements of the cohort per period.
     * @param courseCohortId external cohort
     * @param granularity size of each period
     * @param window bounds applied to the ledgers
     * @return the timeline, NO_DATA when the window has no movement
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if access is not verified
     */
    CourseEconomyTimelineResponse timeline(String courseCohortId, EconomyGranularity granularity,
                                           EconomyWindow window);

    /**
     * Totals of every cohort of the organization of the request (tpi-accounting#374), ADMIN only.
     * Each total is the exact sum of those cohort summaries with the same window: there is no
     * platform-wide total.
     * @param window bounds applied to the ledger values (earned, spent, lives lost)
     * @return the summary, NO_DATA when no cohort of the organization has an account
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if the caller is not ADMIN
     */
    PlatformEconomySummaryResponse platformSummary(EconomyWindow window);
}
