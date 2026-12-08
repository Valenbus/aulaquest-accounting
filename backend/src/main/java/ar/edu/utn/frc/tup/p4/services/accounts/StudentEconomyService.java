package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyWindow;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.StudentEconomySummaryResponse;

/**
 * The wallet of the authenticated student in one cohort, paged by the server
 * (docs/plan-paginacion-servidor.md, P4): the coins, lives and item movements in one list and
 * the totals of a period, so the front asks for one page instead of reading every page of the
 * three histories. The student is always the caller, taken from the platform identity.
 */
public interface StudentEconomyService {

    /**
     * Own movements of the three ledgers, with the filters of the cohort movements. Each row is
     * the one the own histories show: no person who performed it and no free reason of a reversal.
     * @param courseCohortId external cohort
     * @param query paging, window and filters; any student in it is replaced by the caller
     * @return one page of the own movements
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException if the
     *         enrollment has not created the account yet
     */
    CourseMovementsPage myMovements(String courseCohortId, CourseMovementsQuery query);

    /**
     * Own totals of a period, with the same sums as the cohort summary.
     * @param courseCohortId external cohort
     * @param window bounds applied to the ledger values (earned, spent, lives lost)
     * @return the totals of the caller
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException if the
     *         enrollment has not created the account yet
     */
    StudentEconomySummaryResponse mySummary(String courseCohortId, EconomyWindow window);
}
