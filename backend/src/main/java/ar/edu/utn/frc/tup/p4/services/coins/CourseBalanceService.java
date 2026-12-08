package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesQuery;

/** Coins of the accounts of a cohort, for whoever may move coins by hand in it. */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public interface CourseBalanceService {

    /**
     * The coins of the accounts of a cohort, with the authorization of the manual grants.
     * @param courseId external cohort identifier
     * @param query paging and filters
     * @return one page, ordered by student
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if the caller may not
     *     move coins by hand in the cohort
     */
    CourseBalancesPage balances(String courseId, CourseBalancesQuery query);
}
