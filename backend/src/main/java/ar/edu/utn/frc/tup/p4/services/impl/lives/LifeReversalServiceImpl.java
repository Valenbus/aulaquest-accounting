package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ReversalLifeOutcome;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyReversedException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.lives.LifeReversalService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reverses the life movement of a settled attempt. The PAR-12 maximum is
 * read with {@code prefetched}, under the account lock, so Courses is never
 * called here: the handler asked for it before the transaction. It is only
 * read when there is a lost life to give back.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lives.writer.enabled", havingValue = "true", matchIfMissing = false)
public class LifeReversalServiceImpl implements LifeReversalService {

    /** Audit action of a life reversal. */
    static final String AUDIT_ACTION = "LIFE_REVERSAL";

    /** Lives that one lost life, or one recovery, moves. */
    private static final int ONE_LIFE = 1;

    /** Account access: lock, activity and counters. */
    private final AccountAccessService accountAccessService;

    /** Effective PAR-12 of the cohort, prefetched by the handler. */
    private final LifeParametersProvider lifeParametersProvider;

    /** Reads of the ledger: the entry of the attempt and its reversal. */
    private final LivesLedgerRepository ledgerRepository;

    /** Ledger writer that records the LIFE_REVERSAL entry and its event. */
    private final LivesLedgerWriteService livesLedgerWriteService;

    /** The only writer of the audit log. */
    private final AuditLogger auditLogger;

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<LivesLedgerEntryEntity> findAttemptEntry(UUID accountId, String challengeId) {
        return ledgerRepository.findAttemptEntry(accountId, challengeId);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean isReversed(LivesLedgerEntryEntity original) {
        return ledgerRepository.findReversalOfForUpdate(original.getId()).isPresent();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public LivesLedgerEntryEntity reverseAttemptEntry(UUID accountId, LivesLedgerEntryEntity original,
                                                      UUID actorId, ActorRole actorRole, String reason) {
        StudentAccount account = accountAccessService.lockById(accountId);
        account.requireActive();
        if (ledgerRepository.findReversalOfForUpdate(original.getId()).isPresent()) {
            throw new AttemptAlreadyReversedException(accountId, original.getSourceReferenceId());
        }
        int current = account.getCurrentLives();
        int quantity;
        if (isLoss(original)) {
            // The loss is forgotten even when the entry is zero (the tie-break of the
            // ranking); the account stops as critical if it never counted it.
            account.restoreLifeLost();
            // A loss that the ledger truncated at zero lives gives back no life.
            quantity = account.creditLives(Math.min(Math.abs(original.getQuantity()), ONE_LIFE),
                    maxLives(account));
        } else {
            quantity = takeBackLife(account);
        }
        int livesAfter = current + quantity;
        accountAccessService.saveLocked(account);
        LivesLedgerEntryEntity reversal = livesLedgerWriteService.recordReversal(original, quantity, livesAfter,
                actorId, actorRole, reason);
        auditReversal(accountId, original.getId(), actorId, actorRole, quantity, livesAfter);
        return reversal;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean isAttemptReversed(UUID accountId, String challengeId) {
        return ledgerRepository.existsReversalForAttempt(accountId, challengeId);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean reverseAttemptLife(UUID accountId, String challengeId, AttemptState state, UUID actorId,
                                      ActorRole actorRole, String reason) {
        if (state.lifeLost()) {
            LivesLedgerEntryEntity loss = ledgerRepository.findLatestLossEntry(accountId, challengeId)
                    .filter(LifeReversalServiceImpl::isLoss)
                    .orElseThrow(() -> new IllegalStateException("Attempt " + challengeId + " lost a life but"
                            + " its ledger holds no loss"));
            reverseAttemptEntry(accountId, loss, actorId, actorRole, reason);
            return true;
        }
        if (!state.lifeRecovered()) {
            return false;
        }
        Optional<LivesLedgerEntryEntity> credit = ledgerRepository.findLatestRecoveryEntry(accountId, challengeId)
                .filter(entry -> isRecoveryCredit(entry) && entry.getQuantity() == ONE_LIFE);
        if (credit.isPresent()) {
            reverseAttemptEntry(accountId, credit.get(), actorId, actorRole, reason);
        } else {
            reverseWithoutOriginal(accountId, challengeId, actorId, actorRole, reason);
        }
        return true;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ReversalLifeOutcome> findReversalLifeOutcome(
            UUID accountId, String challengeId, AttemptState state) {
        if (!state.lifeLost() && !state.lifeRecovered()) {
            return Optional.of(new ReversalLifeOutcome(0, ChallengeLifeOutcomeReason.REVERSED_NO_LIFE_CHANGE));
        }
        Optional<LivesLedgerEntryEntity> reversalOpt = ledgerRepository.findReversalEntryForAttempt(
                accountId, challengeId);
        if (reversalOpt.isEmpty()) {
            return Optional.empty();
        }
        LivesLedgerEntryEntity reversal = reversalOpt.get();
        int delta = reversal.getQuantity();
        if (delta != 0) {
            return Optional.of(new ReversalLifeOutcome(delta, ChallengeLifeOutcomeReason.REVERSED));
        }
        if (reversal.getReversionOfId() != null) {
            Optional<LivesLedgerEntryEntity> original = ledgerRepository.findByIdAndAccountId(
                    reversal.getReversionOfId(), accountId);
            if (original.isPresent() && original.get().getQuantity() == 0) {
                return Optional.of(new ReversalLifeOutcome(0, ChallengeLifeOutcomeReason.REVERSED_AT_FLOOR));
            }
        }
        return Optional.of(new ReversalLifeOutcome(0, ChallengeLifeOutcomeReason.REVERSED_AT_MAXIMUM));
    }

    // The recovery left no entry that gave a life (the student was at the maximum) but
    // it counts as a life won: it is taken back whole, with a reversal that has no
    // original.
    private void reverseWithoutOriginal(UUID accountId, String challengeId, UUID actorId, ActorRole actorRole,
                                        String reason) {
        StudentAccount account = accountAccessService.lockById(accountId);
        account.requireActive();
        if (ledgerRepository.existsReversalForAttempt(accountId, challengeId)) {
            throw new AttemptAlreadyReversedException(accountId, challengeId);
        }
        int current = account.getCurrentLives();
        int quantity = takeBackLife(account);
        int livesAfter = current + quantity;
        accountAccessService.saveLocked(account);
        livesLedgerWriteService.recordReversalWithoutOriginal(accountId, livesAfter, challengeId, actorId,
                actorRole, reason);
        auditReversal(accountId, challengeId, actorId, actorRole, quantity, livesAfter);
    }

    // With record: it goes out with the commit, and a rollback leaves no line.
    // The reason is free text and may carry personal data: only the ledger
    // stores it.
    private void auditReversal(UUID accountId, Object reference, UUID actorId, ActorRole actorRole, int quantity,
                               int livesAfter) {
        auditLogger.record(AuditEvent.of(AUDIT_ACTION, AuditActor.user(actorId.toString(), actorRole.name()),
                        AuditResult.SUCCESS)
                .accountId(accountId)
                .reference(reference.toString())
                .detail("quantity", quantity)
                .detail("currentLives", livesAfter)
                .build());
    }

    // The entries that cost the student a life: the loss of the closure and the one a
    // rectification to disapproved wrote.
    private static boolean isLoss(LivesLedgerEntryEntity entry) {
        return entry.getMovementType() == LifeMovementType.CHALLENGE_DEDUCT
                || entry.getMovementType() == LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_DEBIT;
    }

    private static boolean isRecoveryCredit(LivesLedgerEntryEntity entry) {
        return entry.getMovementType() == LifeMovementType.CHALLENGE_RECOVERY_CREDIT
                || entry.getMovementType() == LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT;
    }

    // The cohort maximum; the account truncates every credit at it.
    private int maxLives(StudentAccount account) {
        return lifeParametersProvider.prefetched(account.getKey().courseCohortId()).maxLives();
    }

    // A recovered life is taken back whole, if the pending holds stay covered.
    private static int takeBackLife(StudentAccount account) {
        if (account.wouldUncoverReservedLives(ONE_LIFE)) {
            throw new LivesReversalBlockedByPendingHoldsException(account.getAccountId(),
                    account.getCurrentLives() - ONE_LIFE, account.getReservedLives());
        }
        account.debitLives(ONE_LIFE);
        return -ONE_LIFE;
    }
}
