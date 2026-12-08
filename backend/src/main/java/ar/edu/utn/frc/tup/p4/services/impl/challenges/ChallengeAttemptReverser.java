package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ReversalLifeOutcome;
import ar.edu.utn.frc.tup.p4.dtos.challenges.SettledClosure;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyReversedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.NothingToReverseException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.ReversalDataMismatchException;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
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
 * Reverses one settled attempt once the orchestrator has the account locked:
 * coins, life and item charges, in this order, all in the transaction of the
 * orchestrator. The coins reversed are the net of the attempt: its credit plus
 * its adjustments. It computes no amount: it looks up what the settlement left
 * and checks that what Motor repeats matches it. If anything is refused, the
 * exception rolls everything back.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true", matchIfMissing = false)
@SuppressWarnings("PMD.CommentSize")
public class ChallengeAttemptReverser {

    /** Registry of the closures: how the attempt was settled. */
    private final ChallengeSettlementService settlementService;

    /** Reversal of the coins credit of the attempt. */
    private final LedgerReversalService ledgerReversalService;

    /** Reversal of the life movement of the attempt. */
    private final LifeReversalService lifeReversalService;

    /** Reversal of the item charges the attempt spent. */
    private final InventoryChargeRestoreService chargeRestoreService;

    /** Net life and shield state of the attempt after its rectifications. */
    private final ChallengeLifeShieldAdjuster lifeShieldAdjuster;

    /** Authoritative per-attempt life outcome store. */
    private final ChallengeLifeOutcomeService lifeOutcomeService;



    /**
     * Reverses the attempt.
     * @param command closure repeated by Motor and who asked for the reversal
     * @param accountId account already locked and active
     * @return what was given back, for the answer to Motor
     */
    ReversalOutcome reverse(ChallengeReversalCommand command, UUID accountId) {
        ChallengeAttemptCommand closure = command.closure();
        String challengeId = closure.challengeId();
        SettledClosure settled = settlementService.requireSettled(accountId, challengeId);
        requireSameClosure(accountId, closure, settled);
        // The credit of the closure and the adjustments of its rectifications: the net
        // is reversed.
        List<CoinsLedgerEntryEntity> acreditations = ledgerReversalService.findChallengeAcreditations(accountId,
                challengeId);
        // What the closure credited: the credit and, when Motor split it, the bonus (#585).
        BigDecimal credited = acreditations.stream()
                .filter(entry -> entry.getMovementType() == CoinMovementType.CHALLENGE_CREDIT
                        || entry.getMovementType() == CoinMovementType.CHALLENGE_BONUS_CREDIT)
                .map(CoinsLedgerEntryEntity::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        // The net state: the closure plus what its rectifications moved.
        AttemptState state = lifeShieldAdjuster.currentState(accountId, challengeId, settled);
        boolean holdsLife = state.lifeLost() || state.lifeRecovered();
        List<UUID> spent = chargeRestoreService.findSpentChargeItemIds(accountId, challengeId);
        if (chargeRestoreService.anyChargeRestored(accountId, challengeId)
                || lifeReversalService.isAttemptReversed(accountId, challengeId)
                || lifeOutcomeService.isReversed(accountId, challengeId)) {
            throw new AttemptAlreadyReversedException(accountId, challengeId);
        }
        requireSameCoins(accountId, closure, credited);
        // What Motor repeats is its closure: the charges the closure spent, not the ones a
        // rectification spent afterwards.
        requireSameItems(accountId, closure, chargeRestoreService.findClosureSpentChargeItemIds(accountId,
                challengeId));
        if (acreditations.isEmpty() && !holdsLife && spent.isEmpty()) {
            throw new NothingToReverseException(accountId, challengeId);
        }
        // The original credit was compared above. Coins first: the reservations that
        // block a reversal are checked once, against the net, before anything is
        // written.
        // The historical baseline is read before the reversal writes anything.
        lifeOutcomeService.ensureBaseline(accountId, challengeId, closure.eventId());
        if (!acreditations.isEmpty()) {
            ledgerReversalService.reverseChallengeTransactions(
                    acreditations.stream().map(CoinsLedgerEntryEntity::getId).toList(),
                    command.requestedBy(), command.requestedByRole(), command.reason());
        }
        boolean lifeReversed = lifeReversalService.reverseAttemptLife(accountId, challengeId, state,
                command.requestedBy(), command.requestedByRole(), command.reason());
        int restored = spent.isEmpty() ? 0 : chargeRestoreService.restoreChargesForChallenge(accountId,
                challengeId, command.requestedBy(), command.requestedByRole());
        if (acreditations.isEmpty() && !lifeReversed && restored == 0) {
            // Only revoked items were left: nothing came back.
            throw new NothingToReverseException(accountId, challengeId);
        }
        ReversalLifeOutcome lifeOutcome = resolveReversalLifeOutcome(accountId, challengeId, state, lifeReversed);
        ChallengeLifeOutcomeSnapshot snapshot = lifeOutcomeService.recordReversedOutcome(
                accountId, challengeId, lifeOutcome.lifeDelta(), lifeOutcome.reason(), closure.eventId());
        return new ReversalOutcome(!acreditations.isEmpty(), lifeReversed, restored, snapshot);
    }

    private ReversalLifeOutcome resolveReversalLifeOutcome(
            UUID accountId, String challengeId, AttemptState state, boolean lifeReversed) {
        Optional<ReversalLifeOutcome> fromLedger = lifeReversalService.findReversalLifeOutcome(
                accountId, challengeId, state);
        if (fromLedger.isPresent()) {
            return fromLedger.get();
        }
        if (!lifeReversed) {
            return new ReversalLifeOutcome(0, ChallengeLifeOutcomeReason.REVERSED_NO_LIFE_CHANGE);
        }
        throw new IllegalStateException("Missing life reversal ledger entry for confirmed reversal");
    }

    // Type and verdict are what the settlement registered; Motor must repeat them.
    private static void requireSameClosure(UUID accountId, ChallengeAttemptCommand closure, SettledClosure settled) {
        if (closure.challengeType() != settled.challengeType() || closure.verdict() != settled.verdict()) {
            throw new ReversalDataMismatchException(accountId, closure.challengeId(), "challenge_type or result.status");
        }
    }

    // Only an approved NORMAL credits coins. What Motor repeats must be what the
    // ledger holds.
    private static void requireSameCoins(UUID accountId, ChallengeAttemptCommand closure,
                                         BigDecimal actual) {
        boolean credits = closure.challengeType() == ChallengeType.NORMAL
                && closure.verdict() == AttemptStatus.APPROVED;
        BigDecimal expected = credits && closure.coinsAwarded() != null ? closure.coinsAwarded() : BigDecimal.ZERO;
        if (expected.compareTo(actual) != 0) {
            throw new ReversalDataMismatchException(accountId, closure.challengeId(), "resources.coins");
        }
    }

    // Motor lists the items it spent. Every charge the registry says was spent
    // must be listed.
    private static void requireSameItems(UUID accountId, ChallengeAttemptCommand closure, List<UUID> spent) {
        if (!closure.consumedItemIds().containsAll(spent)) {
            throw new ReversalDataMismatchException(accountId, closure.challengeId(), "resources.active_item");
        }
    }
}
