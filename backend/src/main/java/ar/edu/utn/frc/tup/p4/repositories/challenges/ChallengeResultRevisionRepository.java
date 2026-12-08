package ar.edu.utn.frc.tup.p4.repositories.challenges;

import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeResultRevisionEntity;
import java.util.Optional;
import java.util.UUID;

/**
 * Registry of the rectifications that Accounting applied. It needs an open
 * transaction and joins it: the row commits or rolls back with the adjustment it
 * records.
 */
public interface ChallengeResultRevisionRepository {

    /**
     * Inserts the row of an applied revision.
     * @param revision transient row built by its factory
     */
    void insert(ChallengeResultRevisionEntity revision);

    /**
     * Reads with a lock the last revision applied to the attempt, so it sees the last
     * committed row even when the snapshot of the transaction is older.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the revision with the highest number, or empty if the attempt has none
     */
    Optional<AppliedRevision> lockLatest(UUID accountId, String challengeId);

    /**
     * Reads the latest revision applied to the attempt without locking.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the latest revision entity, or empty if the attempt has none
     */
    default Optional<ChallengeResultRevisionEntity> findLatest(UUID accountId, String challengeId) {
        return Optional.empty();
    }
}
