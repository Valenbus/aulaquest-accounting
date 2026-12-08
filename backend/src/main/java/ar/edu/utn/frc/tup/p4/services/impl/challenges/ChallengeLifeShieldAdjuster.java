package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.dtos.challenges.SettledClosure;
import ar.edu.utn.frc.tup.p4.repositories.challenges.AppliedRevision;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeResultRevisionRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryShieldAdjustmentService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.lives.LifeAdjustmentService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Moves the life and the shield of an attempt whose verdict changed, once the
 * orchestrator has the account locked and the coins are written. The state to
 * reach comes from the new verdict with the rules of a normal closure, and it is
 * compared with the state the attempt holds. It writes inside the transaction of
 * the orchestrator; if anything is refused, the exception rolls everything back.
 */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true", matchIfMissing = false)
public class ChallengeLifeShieldAdjuster {

    /** Lives of the student: the loss, the recovery and the ledger entries. */
    private final LifeAdjustmentService lifeAdjustmentService;

    /** Charge of the shield the attempt reserved. */
    private final InventoryShieldAdjustmentService shieldAdjustmentService;

    /** The life hold of the attempt, which says whether a life was at stake. */
    private final LifeHoldTransactionService lifeHoldTransactionService;

    /** Last revision applied to each attempt, which keeps the state after it. */
    private final ChallengeResultRevisionRepository revisionRepository;

    /**
     * State the attempt holds right now: the one its last revision left or, if it was
     * never rectified, the one its closure left. The reversal reverses this net, not
     * the closure.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @param settled how the attempt was closed
     * @return the current state
     */
    AttemptState currentState(UUID accountId, String challengeId, SettledClosure settled) {
        return revisionRepository.lockLatest(accountId, challengeId).map(AppliedRevision::state)
                .orElseGet(() -> initialState(accountId, challengeId, settled));
    }

    /**
     * State of an attempt that was never rectified, deduced from its closure and the
     * ledgers. A recovery closed as approved counts as a life won only if it left an
     * entry that credited one: at the maximum it won nothing.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @param settled how the attempt was closed
     * @return the state the closure left
     */
    AttemptState initialState(UUID accountId, String challengeId, SettledClosure settled) {
        if (settled.challengeType() == ChallengeType.LIVES) {
            // Approved with the student at the maximum won no life: no entry in the ledger.
            return new AttemptState(false, false, settled.verdict() == AttemptStatus.APPROVED
                    && lifeAdjustmentService.hasWonRecoveredLife(accountId, challengeId));
        }
        return new AttemptState(lifeAdjustmentService.hasLostLife(accountId, challengeId),
                shieldAdjustmentService.isShieldSpent(accountId, challengeId), false);
    }

    /**
     * Applies a change of verdict to the life and the shield.
     * @param accountId account of the attempt, already locked
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @param type type of the challenge the attempt belongs to
     * @param verdict verdict after the rectification, different from the one held
     * @param before state the attempt holds
     * @param revision revision of the rectification
     * @return the new state and what moved
     */
    LifeShieldOutcome adjust(UUID accountId, String challengeId, ChallengeType type, AttemptStatus verdict,
                             AttemptState before, int revision) {
        return switch (type) {
            case LIVES -> adjustRecovery(accountId, challengeId, verdict, before, revision);
            case NORMAL -> adjustAttempt(accountId, challengeId, verdict, before, revision);
            // A LLM never costs a life, whatever the verdict.
            case LLM -> LifeShieldOutcome.unchanged(before);
        };
    }

    /**
     * Tells whether the attempt had a life at stake, that is, a life hold in any status.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return true if a life hold is in play
     */
    boolean hadLifeAtStake(UUID accountId, String challengeId) {
        return lifeHoldTransactionService.findLifeHold(accountId, challengeId).isPresent();
    }

    // A recovery attempt has no shield and no coins: only the life it gives.
    private LifeShieldOutcome adjustRecovery(UUID accountId, String challengeId, AttemptStatus verdict,
                                             AttemptState before, int revision) {
        if (verdict == AttemptStatus.DISAPPROVE && before.lifeRecovered()) {
            int delta = lifeAdjustmentService.takeRecoveredLife(accountId, challengeId, revision);
            return new LifeShieldOutcome(new AttemptState(false, false, false), delta, 0);
        }
        if (verdict == AttemptStatus.APPROVED && !before.lifeRecovered()) {
            int delta = lifeAdjustmentService.grantRecoveredLife(accountId, challengeId, revision);
            // At the maximum the entry is zero and no life was won.
            return new LifeShieldOutcome(new AttemptState(false, false, delta > 0), delta, 0);
        }
        return LifeShieldOutcome.unchanged(before);
    }

    // A life is at stake only if the attempt had a life hold, in any status.
    private LifeShieldOutcome adjustAttempt(UUID accountId, String challengeId, AttemptStatus verdict,
                                            AttemptState before, int revision) {
        if (!hadLifeAtStake(accountId, challengeId)) {
            return LifeShieldOutcome.unchanged(before);
        }
        return verdict == AttemptStatus.DISAPPROVE
                ? disapprove(accountId, challengeId, before, revision)
                : approve(accountId, challengeId, before, revision);
    }

    // The shield saves the life if it can be spent; otherwise the life is lost.
    private LifeShieldOutcome disapprove(UUID accountId, String challengeId, AttemptState before, int revision) {
        if (before.lifeLost() || before.shieldSpent()) {
            return LifeShieldOutcome.unchanged(before);
        }
        int charges = shieldAdjustmentService.spendShieldCharge(accountId, challengeId, revision);
        if (charges != 0) {
            return new LifeShieldOutcome(new AttemptState(false, true, false), 0, charges);
        }
        int lifeDelta = lifeAdjustmentService.loseLife(accountId, challengeId, revision);
        return new LifeShieldOutcome(new AttemptState(true, false, false), lifeDelta, 0);
    }

    // The charge of the shield comes back, and so does the life that was lost.
    private LifeShieldOutcome approve(UUID accountId, String challengeId, AttemptState before, int revision) {
        int charges = before.shieldSpent() ? shieldAdjustmentService.restoreShieldCharge(accountId, challengeId,
                revision) : 0;
        int lifeDelta = before.lifeLost() ? lifeAdjustmentService.returnLostLife(accountId, challengeId, revision) : 0;
        return new LifeShieldOutcome(AttemptState.NONE, lifeDelta, charges);
    }
}
