package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeLifeOutcomeEntity;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeLifeOutcomeRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.UUID;

/**
 * Default implementation of {@link ChallengeLifeOutcomeService}.
 * Writes atomically with settlements, rectifications, and reversals, and serves consistent
 * read snapshots that distinguish NOT_SETTLED and UNKNOWN from a confirmed zero delta.
 */
@Service
@RequiredArgsConstructor
@SuppressWarnings("PMD.CommentSize")
public class ChallengeLifeOutcomeServiceImpl implements ChallengeLifeOutcomeService {

    /** max identifier length. */
    private static final int MAX_IDENTIFIER_LENGTH = 36;

    /** outcome repository. */
    private final ChallengeLifeOutcomeRepository outcomeRepository;
    /** account access service. */
    private final AccountAccessService accountAccessService;
    /** historical reconstruction for attempts with no outcome row. */
    private final HistoricalLifeOutcomeResolver historicalResolver;

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ChallengeLifeOutcomeSnapshot recordSettledOutcome(
            UUID accountId,
            String challengeId,
            ChallengeClosureType closureType,
            int lifeDelta,
            ChallengeLifeOutcomeReason lifeReason,
            String eventId) {
        if (outcomeRepository.lockByAccountAndChallenge(accountId, challengeId).isPresent()) {
            throw new IllegalStateException("A life outcome already exists for the attempt being settled");
        }
        ChallengeLifeOutcomeEntity entity = ChallengeLifeOutcomeEntity.settled(
                accountId, challengeId, closureType, lifeDelta, lifeReason, eventId);
        outcomeRepository.insert(entity);
        return entity.toSnapshot();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ChallengeLifeOutcomeSnapshot recordRectifiedOutcome(
            UUID accountId,
            String challengeId,
            int resultRevision,
            int appliedLifeDelta,
            ChallengeLifeOutcomeReason effectiveReason,
            String eventId) {
        ChallengeLifeOutcomeEntity entity = requireOutcome(accountId, challengeId);
        entity.applyRectification(resultRevision, appliedLifeDelta, effectiveReason, eventId);
        outcomeRepository.save(entity);
        return entity.toSnapshot();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ChallengeLifeOutcomeSnapshot recordReversedOutcome(
            UUID accountId,
            String challengeId,
            int reversalLifeDelta,
            ChallengeLifeOutcomeReason reversalReason,
            String eventId) {
        ChallengeLifeOutcomeEntity entity = requireOutcome(accountId, challengeId);
        entity.applyReversal(reversalLifeDelta, reversalReason, eventId);
        outcomeRepository.save(entity);
        return entity.toSnapshot();
    }

    // The row exists: the settlement wrote it, or ensureBaseline captured the historical one before any write.
    private ChallengeLifeOutcomeEntity requireOutcome(UUID accountId, String challengeId) {
        return outcomeRepository.lockByAccountAndChallenge(accountId, challengeId)
                .orElseThrow(() -> new IllegalStateException(
                        "Life outcome baseline missing; ensureBaseline must run before the first write"));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void ensureBaseline(UUID accountId, String challengeId, String eventId) {
        if (outcomeRepository.lockByAccountAndChallenge(accountId, challengeId).isEmpty()) {
            outcomeRepository.insert(historicalResolver.baselineFor(accountId, challengeId, eventId));
        }
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ChallengeLifeOutcomeSnapshot findCurrentSnapshot(UUID accountId, String challengeId) {
        return outcomeRepository.lockByAccountAndChallenge(accountId, challengeId)
                .map(ChallengeLifeOutcomeEntity::toSnapshot)
                .orElseGet(() -> historicalResolver.resolve(accountId, challengeId));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean isReversed(UUID accountId, String challengeId) {
        return outcomeRepository.lockByAccountAndChallenge(accountId, challengeId)
                .map(ChallengeLifeOutcomeEntity::isReversed)
                .orElse(false);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ChallengeLifeOutcomeResponse getAttemptLifeOutcome(AccountKey key, String attemptId) {
        Objects.requireNonNull(key, "key is required");
        validateAttemptId(attemptId);
        StudentAccount account = accountAccessService.findByKey(key);
        ChallengeLifeOutcomeSnapshot snapshot = readSnapshot(account.getAccountId(), attemptId);
        return ChallengeLifeOutcomeResponse.from(key.studentId(), key.courseCohortId(), attemptId, snapshot);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public ChallengeLifeOutcomeSnapshot readSnapshot(UUID accountId, String attemptId) {
        return outcomeRepository.findByAccountAndChallenge(accountId, attemptId)
                .map(ChallengeLifeOutcomeEntity::toSnapshot)
                .orElseGet(() -> historicalResolver.resolve(accountId, attemptId));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public boolean hasOutcomeRow(UUID accountId, String attemptId) {
        return outcomeRepository.findByAccountAndChallenge(accountId, attemptId).isPresent();
    }

    private static void validateAttemptId(String attemptId) {
        if (attemptId == null || attemptId.isBlank() || attemptId.length() > MAX_IDENTIFIER_LENGTH) {
            throw new BusinessException(
                    ApiErrorCode.INVALID_PARAMETER,
                    "attemptId must be a non-blank identifier of at most 36 characters");
        }
    }
}
