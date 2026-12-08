package ar.edu.utn.frc.tup.p4.repositories.challenges;

import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeResultRevisionEntity;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Spring Data access to challenge_result_revisions. It extends Repository and not
 * JpaRepository so it has no save(), which would merge over an existing row: the table
 * is append-only.
 */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public interface JpaChallengeResultRevisionRepository extends Repository<ChallengeResultRevisionEntity, UUID> {

    /**
     * Inserts the row of an applied revision. The columns come from the entity by SpEL, so the
     * method keeps one parameter (Checkstyle allows seven).
     * @param row transient row built by its factory
     * @return 1 if it inserted
     */
    @Modifying
    @Query(value = "INSERT INTO challenge_result_revisions ("
            + "id, account_id, challenge_id, result_revision, target_coins, applied_coins, verdict, "
            + "life_lost, shield_spent, life_recovered, event_id, created_user, created_datetime, "
            + "last_updated_user, last_updated_datetime, is_active) "
            + "VALUES (:#{#row.id.toString()}, :#{#row.accountId.toString()}, :#{#row.challengeId}, "
            + ":#{#row.resultRevision}, :#{#row.targetCoins}, :#{#row.appliedCoins}, "
            + ":#{#row.verdict.name()}, :#{#row.lifeLost}, :#{#row.shieldSpent}, :#{#row.lifeRecovered}, "
            + ":#{#row.eventId}, "
            + "'" + SystemActor.SYSTEM_USER_ID + "', NOW(6), "
            + "'" + SystemActor.SYSTEM_USER_ID + "', NOW(6), TRUE)",
            nativeQuery = true)
    int insert(@Param("row") ChallengeResultRevisionEntity row);

    /**
     * Reads the last revision with a locking read (FOR SHARE), which sees the last
     * committed row even if the snapshot of the transaction is older than it.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the revision with the highest number, or empty if the attempt has none
     */
    @Query(value = "SELECT result_revision AS resultRevision, verdict AS verdict, target_coins AS targetCoins, "
            + "CAST(life_lost AS SIGNED) AS lifeLost, CAST(shield_spent AS SIGNED) AS shieldSpent, "
            + "CAST(life_recovered AS SIGNED) AS lifeRecovered FROM challenge_result_revisions "
            + "WHERE account_id = :accountId AND challenge_id = :challengeId "
            + "ORDER BY result_revision DESC LIMIT 1 FOR SHARE",
            nativeQuery = true)
    Optional<RevisionRow> lockLatest(@Param("accountId") String accountId,
                                     @Param("challengeId") String challengeId);

    /**
     * Reads the latest revision without locking.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the latest revision entity, or empty if absent
     */
    Optional<ChallengeResultRevisionEntity> findFirstByAccountIdAndChallengeIdOrderByResultRevisionDesc(
            UUID accountId, String challengeId);

    /** Columns of a revision as the native query returns them. */
    interface RevisionRow {
        /**
         * Returns the revision number.
         * @return the revision
         */
        int getResultRevision();

        /**
         * Returns the verdict applied after the revision.
         * @return APPROVED or DISAPPROVE
         */
        String getVerdict();

        /**
         * Returns the coins the attempt was worth after the revision.
         * @return the target coins
         */
        BigDecimal getTargetCoins();

        /**
         * Returns whether the attempt cost a life after the revision.
         * @return 1 if so, 0 if not
         */
        int getLifeLost();

        /**
         * Returns whether a shield had a charge spent for the attempt after the revision.
         * @return 1 if so, 0 if not
         */
        int getShieldSpent();

        /**
         * Returns whether a recovery attempt counted as a life won after the revision.
         * @return 1 if so, 0 if not
         */
        int getLifeRecovered();
    }
}
