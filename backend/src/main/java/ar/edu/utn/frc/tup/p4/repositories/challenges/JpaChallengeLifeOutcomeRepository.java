package ar.edu.utn.frc.tup.p4.repositories.challenges;

import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeLifeOutcomeEntity;
import ar.edu.utn.frc.tup.p4.repositories.PersistenceFailures;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;
import java.util.UUID;

/**
 * JPA implementation of {@link ChallengeLifeOutcomeRepository}.
 */
@Repository
@RequiredArgsConstructor
public class JpaChallengeLifeOutcomeRepository implements ChallengeLifeOutcomeRepository {

    /** JPQL lookup of an outcome by account and challenge. */
    private static final String BY_ACCOUNT_AND_CHALLENGE =
            "select o from ChallengeLifeOutcomeEntity o where o.accountId = :accountId and o.challengeId = :challengeId";
    /** param account id. */
    private static final String PARAM_ACCOUNT_ID = "accountId";
    /** param challenge id. */
    private static final String PARAM_CHALLENGE_ID = "challengeId";

    /** entity manager. */
    private final EntityManager entityManager;

    /** {@inheritDoc} */
    @Override
    public void insert(ChallengeLifeOutcomeEntity outcome) {
        requireWriteTransaction();
        try {
            entityManager.persist(outcome);
            entityManager.flush();
        } catch (PersistenceException ex) {
            // Only a real constraint; a lock timeout or deadlock stays contention (#516).
            throw PersistenceFailures.translate(ex, "Challenge life outcome violates a database constraint");
        }
    }

    /** {@inheritDoc} */
    @Override
    public void save(ChallengeLifeOutcomeEntity outcome) {
        requireWriteTransaction();
        try {
            if (!entityManager.contains(outcome)) {
                entityManager.merge(outcome);
            }
            entityManager.flush();
        } catch (PersistenceException ex) {
            throw PersistenceFailures.translate(ex,
                    "Challenge life outcome update violates a database constraint");
        }
    }

    /** {@inheritDoc} */
    @Override
    public Optional<ChallengeLifeOutcomeEntity> lockByAccountAndChallenge(UUID accountId, String challengeId) {
        requireWriteTransaction();
        return entityManager.createQuery(BY_ACCOUNT_AND_CHALLENGE, ChallengeLifeOutcomeEntity.class)
                .setParameter(PARAM_ACCOUNT_ID, accountId)
                .setParameter(PARAM_CHALLENGE_ID, challengeId)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultStream()
                .findFirst();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<ChallengeLifeOutcomeEntity> findByAccountAndChallenge(UUID accountId, String challengeId) {
        return entityManager.createQuery(BY_ACCOUNT_AND_CHALLENGE, ChallengeLifeOutcomeEntity.class)
                .setParameter(PARAM_ACCOUNT_ID, accountId)
                .setParameter(PARAM_CHALLENGE_ID, challengeId)
                .getResultStream()
                .findFirst();
    }

    private static void requireWriteTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("An active writable transaction is required");
        }
    }
}
