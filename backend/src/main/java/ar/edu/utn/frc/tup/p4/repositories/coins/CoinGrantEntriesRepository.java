package ar.edu.utn.frc.tup.p4.repositories.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesQuery;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntryResponse;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Manual grants of every cohort of one organization, one row per student. It does not filter by a
 * student, because it is not the account of one student: it lists entries and never adds up
 * amounts of different cohorts.
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public interface CoinGrantEntriesRepository {

    /**
     * One page of the entries, newest first, ties broken by id.
     * @param organizationId organization of the request
     * @param query paging, window and filters
     * @return the entries of the page
     */
    List<CoinGrantEntryResponse> findPage(String organizationId, CoinGrantEntriesQuery query);

    /**
     * How many entries match the filters.
     * @param organizationId organization of the request
     * @param query window and filters; paging is ignored
     * @return the count
     */
    long count(String organizationId, CoinGrantEntriesQuery query);

    /**
     * One manual grant of a cohort, with its void state.
     * @param organizationId organization of the request
     * @param courseId external cohort identifier
     * @param ledgerEntryId the grant entry
     * @return the grant, or empty when it is not a manual grant of that cohort and organization
     */
    Optional<CoinGrantEntryResponse> findInCohort(String organizationId, String courseId, UUID ledgerEntryId);
}
