package ar.edu.utn.frc.tup.p4.repositories.challenges;

import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeSettlementEntity;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Spring Data access to challenge_settlements. It extends Repository and not
 * JpaRepository so it has no save(), which would merge over an existing row.
 * Querying before inserting would race between threads, and INSERT IGNORE
 * turns any error into a warning: the insert is a single native statement.
 */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public interface JpaChallengeSettlementRepository extends Repository<ChallengeSettlementEntity, UUID> {

    /** Name of the parameter with the account. */
    String PARAM_ACCOUNT_ID = "accountId";

    /** Name of the parameter with the attempt. */
    String PARAM_CHALLENGE_ID = "challengeId";

    /**
     * Inserts the row unless the account already has one for the attempt.
     * A duplicate changes nothing: id = id leaves the existing row as it is.
     * @param id identifier of the new row
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @param closureType COMPLETED or ABORTED
     * @param challengeType challenge type, or null for an abort
     * @param verdict verdict, or null for an abort
     * @param eventId eventId of the closure
     * @return 1 if it inserted, 0 if the row already existed
     */
    @Modifying
    @Query(value = "INSERT INTO challenge_settlements ("
            + "id, account_id, challenge_id, closure_type, challenge_type, verdict, event_id, "
            + "created_user, created_datetime, last_updated_user, last_updated_datetime, is_active) "
            + "VALUES (:id, :accountId, :challengeId, :closureType, :challengeType, :verdict, :eventId, "
            + "'" + SystemActor.SYSTEM_USER_ID + "', NOW(6), "
            + "'" + SystemActor.SYSTEM_USER_ID + "', NOW(6), TRUE) "
            + "ON DUPLICATE KEY UPDATE id = id",
            nativeQuery = true)
    int registerIfAbsent(@Param("id") String id,
                         @Param(PARAM_ACCOUNT_ID) String accountId,
                         @Param(PARAM_CHALLENGE_ID) String challengeId,
                         @Param("closureType") String closureType,
                         @Param("challengeType") String challengeType,
                         @Param("verdict") String verdict,
                         @Param("eventId") String eventId);

    /**
     * Reads how the attempt was closed with a locking read (FOR SHARE), which
     * sees the last committed row even if the snapshot of the transaction is
     * older than it.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the closure type, or empty if the attempt has no row
     */
    @Query(value = "SELECT closure_type FROM challenge_settlements "
            + "WHERE account_id = :accountId AND challenge_id = :challengeId FOR SHARE",
            nativeQuery = true)
    Optional<String> lockClosureType(@Param(PARAM_ACCOUNT_ID) String accountId,
                                     @Param(PARAM_CHALLENGE_ID) String challengeId);

    /**
     * Reads the closure of the attempt (type, challenge type and verdict) with a locking read
     * (FOR SHARE), like {@link #lockClosureType}.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the closure, or empty if the attempt has no row
     */
    @Query(value = "SELECT closure_type AS closureType, challenge_type AS challengeType, verdict AS verdict "
            + "FROM challenge_settlements "
            + "WHERE account_id = :accountId AND challenge_id = :challengeId FOR SHARE",
            nativeQuery = true)
    Optional<ClosureRow> lockClosure(@Param(PARAM_ACCOUNT_ID) String accountId,
                                     @Param(PARAM_CHALLENGE_ID) String challengeId);

    /**
     * Reads the settlement row without locking.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the settlement row, or empty if absent
     */
    Optional<ChallengeSettlementEntity> findByAccountIdAndChallengeId(UUID accountId, String challengeId);

    /** Columns of a closure as the native query returns them. */
    interface ClosureRow {
        /**
         * Returns how the attempt closed.
         * @return COMPLETED or ABORTED
         */
        String getClosureType();

        /**
         * Returns the type of the challenge.
         * @return the type, null for an abort
         */
        String getChallengeType();

        /**
         * Returns the verdict.
         * @return the verdict, null for an abort
         */
        String getVerdict();
    }
}
