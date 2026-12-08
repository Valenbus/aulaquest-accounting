package ar.edu.utn.frc.tup.p4.repositories.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeResultRevisionEntity;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Adapts the registry to its native statements. Every method is MANDATORY:
 * outside a transaction it fails, instead of committing the row apart from the
 * adjustment it records.
 */
@Repository
@RequiredArgsConstructor
public class ChallengeResultRevisionRepositoryAdapter implements ChallengeResultRevisionRepository {

    /** Spring Data access with the native statements. */
    private final JpaChallengeResultRevisionRepository jpaRepository;

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(ChallengeResultRevisionEntity revision) {
        jpaRepository.insert(revision);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<AppliedRevision> lockLatest(UUID accountId, String challengeId) {
        return jpaRepository.lockLatest(accountId.toString(), challengeId)
                .map(row -> new AppliedRevision(row.getResultRevision(), AttemptStatus.valueOf(row.getVerdict()),
                        row.getTargetCoins(), new AttemptState(row.getLifeLost() != 0, row.getShieldSpent() != 0,
                        row.getLifeRecovered() != 0)));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ChallengeResultRevisionEntity> findLatest(UUID accountId, String challengeId) {
        return jpaRepository.findFirstByAccountIdAndChallengeIdOrderByResultRevisionDesc(accountId, challengeId);
    }
}
