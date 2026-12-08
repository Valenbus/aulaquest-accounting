package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountPublicDetail;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountStateResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingPageQuery;

/**
 * Person 1 application queries. Implementations resolve identity and authorize before reading.
 * Read-only persistence, no write locks; inactive and zero-valued accounts remain readable.
 * Single-account misses throw AccountNotFoundException. Authorization errors are never empty results.
 */
public interface AccountQueryService {

    /**
     * Returns the authenticated student's own state, deriving availableBalance.
     * @param courseCohortId cohort; student identity cannot be supplied by the caller
     * @return full state projection
     */
    AccountStateResponse getMyState(String courseCohortId);

    /**
     * Returns state for ADMIN or a PROFESSOR with a verified cohort relationship.
     * @param key target student and cohort
     * @return full state projection
     */
    AccountStateResponse getStateForStaff(AccountKey key);

    /**
     * Returns ranking input for an authorized consumer, without calculating positions.
     * @param courseCohortId cohort
     * @param query validated page and size
     * @return active account summaries with a next-page indicator
     */
    RankingAccountPage getRankingSummary(String courseCohortId, RankingPageQuery query);

    /**
     * Returns the row of one student, expanded in the ranking of an authorized
     * consumer. Same gate as the bulk summary, and an inactive account is a
     * miss: it is not part of the visible ranking.
     * @param key target student and cohort
     * @return reduced detail, without identifiers
     */
    AccountPublicDetail getPublicDetail(AccountKey key);

}
