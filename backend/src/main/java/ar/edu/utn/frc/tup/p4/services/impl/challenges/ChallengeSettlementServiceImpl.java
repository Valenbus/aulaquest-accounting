package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.dtos.challenges.SettledClosure;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeSettlementEntity;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyAbortedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadySettledException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptNotSettledException;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeClosureSummary;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeSettlementRepository;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * Writes the registry of closures. Not behind the flag of the resolver: the
 * reservation is meant to read it too. The insert and the read of the first
 * closure are current reads, so the guard holds in any isolation level.
 */
@Service
@RequiredArgsConstructor
public class ChallengeSettlementServiceImpl implements ChallengeSettlementService {

    /** Rows of the registry, written by a native insert. */
    private final ChallengeSettlementRepository repository;

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void registerCompleted(UUID accountId, String challengeId, ChallengeType challengeType,
                                  AttemptStatus verdict, String eventId) {
        register(ChallengeSettlementEntity.completed(UUID.randomUUID(), accountId, challengeId,
                challengeType, verdict, eventId));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void registerAborted(UUID accountId, String challengeId, String eventId) {
        register(ChallengeSettlementEntity.aborted(UUID.randomUUID(), accountId, challengeId, eventId));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireNotClosed(UUID accountId, String challengeId) {
        repository.lockClosureType(accountId, challengeId)
                .ifPresent(first -> throwAlreadyClosed(first, accountId, challengeId));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public SettledClosure requireSettled(UUID accountId, String challengeId) {
        ChallengeClosureSummary closure = repository.lockClosure(accountId, challengeId)
                .filter(found -> found.closureType() == ChallengeClosureType.COMPLETED)
                .orElseThrow(() -> new AttemptNotSettledException(accountId, challengeId));
        return new SettledClosure(closure.challengeType(), closure.verdict());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<LocalDateTime> findClosureDatetime(UUID accountId, String challengeId) {
        return repository.findByAccountAndChallenge(accountId, challengeId)
                .map(ChallengeSettlementEntity::getCreatedDatetime);
    }

    private void register(ChallengeSettlementEntity settlement) {
        if (repository.registerIfAbsent(settlement) == 0) {
            rejectSecondClosure(settlement.getAccountId(), settlement.getChallengeId());
        }
    }

    // The reason tells how the first closure ended, not which one came now.
    // The insert already saw the row: if the locked read misses it, the
    // registry is broken and it fails as a technical error.
    private void rejectSecondClosure(UUID accountId, String challengeId) {
        ChallengeClosureType first = repository.lockClosureType(accountId, challengeId)
                .orElseThrow(() -> new IllegalStateException("The closure of attempt " + challengeId
                        + " in account " + accountId + " was not found after a duplicate insert"));
        throwAlreadyClosed(first, accountId, challengeId);
    }

    private static void throwAlreadyClosed(ChallengeClosureType first, UUID accountId, String challengeId) {
        if (first == ChallengeClosureType.ABORTED) {
            throw new AttemptAlreadyAbortedException(accountId, challengeId);
        }
        throw new AttemptAlreadySettledException(accountId, challengeId);
    }
}
