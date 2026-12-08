package ar.edu.utn.frc.tup.p4.repositories.challenges;

import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeLifeOutcomeEntity;

import java.util.Optional;
import java.util.UUID;

/**
 * Persistence boundary for {@code challenge_life_outcomes}.
 * Write operations and locks require an active writable transaction.
 */
public interface ChallengeLifeOutcomeRepository {

    /**
     * Inserts a new life outcome row and flushes immediately.
     * @param outcome transient outcome entity
     */
    void insert(ChallengeLifeOutcomeEntity outcome);

    /**
     * Flushes updates to a managed life outcome row in the current write transaction.
     * @param outcome managed outcome entity
     */
    void save(ChallengeLifeOutcomeEntity outcome);

    /**
     * Locks the life outcome row of an account and challenge (SELECT ... FOR UPDATE).
     * @param accountId account identifier, already locked by the caller
     * @param challengeId challenge attempt identifier
     * @return locked outcome entity, or empty when absent
     */
    Optional<ChallengeLifeOutcomeEntity> lockByAccountAndChallenge(UUID accountId, String challengeId);

    /**
     * Reads the life outcome row of an account and challenge without locking.
     * @param accountId account identifier
     * @param challengeId challenge attempt identifier
     * @return outcome entity, or empty when absent
     */
    Optional<ChallengeLifeOutcomeEntity> findByAccountAndChallenge(UUID accountId, String challengeId);
}
