package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementEntry;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;

import java.util.List;

/**
 * Movements of every account of one cohort, for its teaching staff: the coins and lives ledgers
 * and the item history, merged newest first. It is a cohort-wide read like the ranking, and like
 * the ranking each row names its student. It never adds amounts of different cohorts and never
 * locks anything. A cohort read keeps to the organization of the work when one is open.
 */
public interface CourseMovementsRepository {

    /**
     * Reads one page of the movements of the cohort, newest first, ties broken by id.
     * @param cohortId external cohort identity
     * @param query paging, window and filters
     * @return the movements of the page, each one as the history of its student returns it
     */
    List<CourseMovementEntry> findPage(String cohortId, CourseMovementsQuery query);

    /**
     * Counts the movements {@link #findPage} pages through.
     * @param cohortId external cohort identity
     * @param query window and filters; its paging is ignored
     * @return how many movements match
     */
    long count(String cohortId, CourseMovementsQuery query);
}
