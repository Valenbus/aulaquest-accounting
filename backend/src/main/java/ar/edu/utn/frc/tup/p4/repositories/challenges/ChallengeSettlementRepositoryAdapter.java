package ar.edu.utn.frc.tup.p4.repositories.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeSettlementEntity;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Adapts the registry to its native statements. Every method is MANDATORY:
 * outside a transaction it fails, instead of committing the row apart from
 * the closure it records.
 */
@Repository
@RequiredArgsConstructor
public class ChallengeSettlementRepositoryAdapter implements ChallengeSettlementRepository {

    /** Spring Data access with the native statements. */
    private final JpaChallengeSettlementRepository jpaRepository;

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int registerIfAbsent(ChallengeSettlementEntity settlement) {
        return jpaRepository.registerIfAbsent(settlement.getId().toString(),
                settlement.getAccountId().toString(), settlement.getChallengeId(),
                settlement.getClosureType().name(), nameOrNull(settlement.getChallengeType()),
                nameOrNull(settlement.getVerdict()), settlement.getEventId());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ChallengeClosureType> lockClosureType(UUID accountId, String challengeId) {
        return jpaRepository.lockClosureType(accountId.toString(), challengeId)
                .map(ChallengeClosureType::valueOf);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ChallengeClosureSummary> lockClosure(UUID accountId, String challengeId) {
        return jpaRepository.lockClosure(accountId.toString(), challengeId)
                .map(row -> new ChallengeClosureSummary(ChallengeClosureType.valueOf(row.getClosureType()),
                        row.getChallengeType() == null ? null : ChallengeType.valueOf(row.getChallengeType()),
                        row.getVerdict() == null ? null : AttemptStatus.valueOf(row.getVerdict())));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ChallengeSettlementEntity> findByAccountAndChallenge(UUID accountId, String challengeId) {
        return jpaRepository.findByAccountIdAndChallengeId(accountId, challengeId);
    }

    // An abort has no challenge type nor verdict: the column stays NULL.
    private static String nameOrNull(Enum<?> value) {
        return value == null ? null : value.name();
    }
}
