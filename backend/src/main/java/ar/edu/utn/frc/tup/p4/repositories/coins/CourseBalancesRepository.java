package ar.edu.utn.frc.tup.p4.repositories.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalanceResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesQuery;

import java.util.List;

/** Coins of the accounts of one cohort, inside the organization of the request. */
public interface CourseBalancesRepository {

    /**
     * One page of the accounts, ordered by student.
     * @param cohortId external cohort identifier
     * @param query paging and filters
     * @return the accounts of the page
     */
    List<CourseBalanceResponse> findPage(String cohortId, CourseBalancesQuery query);

    /**
     * How many accounts match the filters.
     * @param cohortId external cohort identifier
     * @param query filters; paging is ignored
     * @return the count
     */
    long count(String cohortId, CourseBalancesQuery query);
}
