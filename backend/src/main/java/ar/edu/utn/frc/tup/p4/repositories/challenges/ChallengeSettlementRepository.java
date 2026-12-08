package ar.edu.utn.frc.tup.p4.repositories.challenges;

import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeSettlementEntity;
import java.util.Optional;
import java.util.UUID;

/**
 * Registry of the closures of Motor that Accounting processed. It needs an
 * open transaction and joins it: the row commits or rolls back with the
 * closure it records.
 */
public interface ChallengeSettlementRepository {

    /**
     * Inserts the row unless the account already has one for the attempt.
     * Never throws on a duplicate and never changes the existing row.
     * @param settlement transient row built by its factories
     * @return 1 if it inserted, 0 if the attempt already had a row
     */
    int registerIfAbsent(ChallengeSettlementEntity settlement);

    /**
     * Reads with a lock how the attempt was closed, so it sees the last
     * committed row even when the snapshot of the transaction is older.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the closure type, or empty if the attempt has no row
     */
    Optional<ChallengeClosureType> lockClosureType(UUID accountId, String challengeId);

    /**
     * Reads with a lock how the attempt was closed: the closure type and, for a
     * settlement, the challenge type and the verdict. Same locking read as
     * {@link #lockClosureType}.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the closure, or empty if the attempt has no row
     */
    Optional<ChallengeClosureSummary> lockClosure(UUID accountId, String challengeId);

    /**
     * Reads the settlement row of an account and challenge without locking.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the settlement entity, or empty if the attempt has no row
     */
    default Optional<ChallengeSettlementEntity> findByAccountAndChallenge(UUID accountId, String challengeId) {
        return Optional.empty();
    }
}
