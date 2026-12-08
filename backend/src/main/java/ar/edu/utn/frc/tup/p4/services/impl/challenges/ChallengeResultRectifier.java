package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.dtos.challenges.SettledClosure;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeResultRevisionEntity;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyReversedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.RevisionConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.StaleRevisionException;
import ar.edu.utn.frc.tup.p4.repositories.challenges.AppliedRevision;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeResultRevisionRepository;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.coins.ChallengeAdjustmentService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryChargeRestoreService;
import ar.edu.utn.frc.tup.p4.services.lives.LifeReversalService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Applies the rectification of one settled attempt once the account is locked. It
 * only acts when the verdict changes: then it writes the difference between the
 * total Motor reports and the coins already credited, and moves the life and the
 * shield of the attempt in that order; with the same verdict only the revision is
 * recorded. If anything is refused, the exception rolls everything back.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true", matchIfMissing = false)
@SuppressWarnings("PMD.CommentSize")
public class ChallengeResultRectifier {

    /** Registry of the closures: only a settled attempt can be rectified. */
    private final ChallengeSettlementService settlementService;

    /** Coins already credited to the attempt, and whether any was reversed. */
    private final LedgerReversalService ledgerReversalService;

    /** Whether the life movement of the attempt was reversed. */
    private final LifeReversalService lifeReversalService;

    /** Life and shield of the attempt when its verdict changes. */
    private final ChallengeLifeShieldAdjuster lifeShieldAdjuster;

    /** Whether the item charges of the attempt were given back. */
    private final InventoryChargeRestoreService chargeRestoreService;

    /** Writes the adjustment to the ledger. */
    private final ChallengeAdjustmentService adjustmentService;

    /** Last revision applied to each attempt. */
    private final ChallengeResultRevisionRepository revisionRepository;

    /** Authoritative per-attempt life outcome store. */
    private final ChallengeLifeOutcomeService lifeOutcomeService;



    /**
     * Applies the rectification.
     * @param command revision, verdict and total of coins reported by Motor
     * @param accountId account already locked and active
     * @return what was written, for the answer to Motor
     */
    AdjustmentOutcome rectify(ChallengeRectificationCommand command, UUID accountId) {
        String challengeId = command.challengeId();
        SettledClosure settled = settlementService.requireSettled(accountId, challengeId);
        List<CoinsLedgerEntryEntity> acreditations = ledgerReversalService.findChallengeAcreditations(accountId,
                challengeId);
        requireNotReversed(accountId, challengeId, acreditations);
        BigDecimal credited = acreditations.stream().map(CoinsLedgerEntryEntity::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        Optional<AppliedRevision> latest = revisionRepository.lockLatest(accountId, challengeId);
        if (latest.isPresent() && command.resultRevision() <= latest.get().resultRevision()) {
            // A resend of the revision that was applied: nothing moves and nothing is
            // recorded.
            return sameRevision(accountId, command, latest.get(), credited);
        }
        // The verdict Accounting holds, never the previous_status of Motor: a lost or
        // reordered event corrects itself.
        AttemptStatus held = latest.map(AppliedRevision::verdict).orElse(settled.verdict());
        BigDecimal delta = coinsDelta(command, settled, held, credited);
        // The historical baseline is read before this revision writes anything.
        lifeOutcomeService.ensureBaseline(accountId, challengeId, command.eventId());
        if (delta.signum() != 0) {
            adjustmentService.applyAdjustment(accountId, challengeId, delta, command.resultRevision());
        }
        // The state is carried on even when the verdict does not change.
        AttemptState before = latest.map(AppliedRevision::state)
                .orElseGet(() -> lifeShieldAdjuster.initialState(accountId, challengeId, settled));
        boolean verdictChanged = command.status() != held;
        LifeShieldOutcome moved = verdictChanged
                ? lifeShieldAdjuster.adjust(accountId, challengeId, settled.challengeType(), command.status(),
                        before, command.resultRevision())
                : LifeShieldOutcome.unchanged(before);
        revisionRepository.insert(ChallengeResultRevisionEntity.applied(accountId, challengeId,
                command.resultRevision(), command.targetCoins(), delta, command.status(), command.eventId())
                .withState(moved.state()));
        ChallengeLifeOutcomeReason effectiveReason = null;
        if (verdictChanged) {
            // The reason must agree with the net delta that is published, so it is read after the move.
            Integer netBefore = lifeOutcomeService.findCurrentSnapshot(accountId, challengeId).netLifeDelta();
            Integer netAfter = netBefore == null ? null : netBefore + moved.lifeDelta();
            effectiveReason = resolveEffectiveReason(settled.challengeType(), command.status(), moved, netAfter,
                    lifeShieldAdjuster.hadLifeAtStake(accountId, challengeId));
        }
        ChallengeLifeOutcomeSnapshot snapshot = lifeOutcomeService.recordRectifiedOutcome(
                accountId, challengeId, command.resultRevision(), moved.lifeDelta(),
                effectiveReason, command.eventId());
        return new AdjustmentOutcome(delta, credited.add(delta), moved.lifeDelta(), moved.chargesDelta(), snapshot);
    }

    // Only a change of verdict moves coins; with the same verdict the revision is
    // discarded. A LIVES recovery and an LLM never credit coins, whatever Motor
    // reports.
    private static BigDecimal coinsDelta(ChallengeRectificationCommand command, SettledClosure settled,
                                         AttemptStatus held, BigDecimal credited) {
        boolean creditsCoins = settled.challengeType() != ChallengeType.LIVES
                && settled.challengeType() != ChallengeType.LLM;
        boolean movesCoins = command.status() != held && creditsCoins;
        return movesCoins ? command.targetCoins().subtract(credited) : BigDecimal.ZERO;
    }

    // The same revision with the same verdict and total is a resend; with another
    // one it is a conflict, and an older revision is stale.
    private AdjustmentOutcome sameRevision(UUID accountId, ChallengeRectificationCommand command,
                                           AppliedRevision latest, BigDecimal credited) {
        if (command.resultRevision() < latest.resultRevision()) {
            throw new StaleRevisionException(accountId, command.challengeId(), command.resultRevision(),
                    latest.resultRevision());
        }
        if (command.status() != latest.verdict() || command.targetCoins().compareTo(latest.targetCoins()) != 0) {
            throw new RevisionConflictException(accountId, command.challengeId(), command.resultRevision());
        }
        ChallengeLifeOutcomeSnapshot snapshot = lifeOutcomeService.findCurrentSnapshot(accountId,
                command.challengeId());
        return new AdjustmentOutcome(BigDecimal.ZERO, credited, 0, 0, snapshot);
    }

    // A recovery: disapproved wins nothing; approved wins a life only if one was credited.
    private static ChallengeLifeOutcomeReason resolveRecoveryReason(AttemptStatus verdict,
                                                                    LifeShieldOutcome moved) {
        if (verdict == AttemptStatus.DISAPPROVE) {
            return ChallengeLifeOutcomeReason.RECOVERY_FAILED;
        }
        return moved.lifeDelta() > 0
                ? ChallengeLifeOutcomeReason.LIFE_RECOVERED
                : ChallengeLifeOutcomeReason.RECOVERY_AT_MAXIMUM;
    }

    private static ChallengeLifeOutcomeReason resolveEffectiveReason(
            ChallengeType type, AttemptStatus verdict, LifeShieldOutcome moved, Integer netAfter, boolean lifeAtStake) {
        if (type == ChallengeType.LLM) {
            return ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE;
        }
        if (type == ChallengeType.LIVES) {
            return resolveRecoveryReason(verdict, moved);
        }
        boolean netLoss = netAfter != null && netAfter < 0;
        if (verdict == AttemptStatus.APPROVED) {
            if (!lifeAtStake) {
                return ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE;
            }
            // A loss that could not be given back (lives already at the maximum) is still a loss.
            return netLoss
                    ? ChallengeLifeOutcomeReason.LIFE_DEDUCTED
                    : ChallengeLifeOutcomeReason.APPROVED_NO_LIFE_CHANGE;
        }
        if (moved.state().shieldSpent()) {
            return ChallengeLifeOutcomeReason.SHIELD_APPLIED;
        }
        // A loss in force is LIFE_DEDUCTED even with a net of 0: at 0 lives the entry is worth 0 and the
        // loss still counts for totalLivesLost (#479), so NO_LIFE_AT_STAKE would tell Motor something false.
        if (moved.state().lifeLost()) {
            return ChallengeLifeOutcomeReason.LIFE_DEDUCTED;
        }
        return ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE;
    }

    // An attempt that was reversed is not rectified: its coins, its life or its
    // charges came back.
    private void requireNotReversed(UUID accountId, String challengeId, List<CoinsLedgerEntryEntity> acreditations) {
        if (ledgerReversalService.anyReversed(acreditations)
                || lifeReversalService.isAttemptReversed(accountId, challengeId)
                || chargeRestoreService.anyChargeRestored(accountId, challengeId)
                || lifeOutcomeService.isReversed(accountId, challengeId)) {
            throw new AttemptAlreadyReversedException(accountId, challengeId);
        }
    }
}
