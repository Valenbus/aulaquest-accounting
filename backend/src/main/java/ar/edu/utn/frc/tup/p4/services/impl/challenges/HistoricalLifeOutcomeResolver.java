package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.shared.TransactionPhase;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeLifeOutcomeEntity;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeResultRevisionEntity;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeSettlementEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeResultRevisionRepository;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeSettlementRepository;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsLedgerLookup;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAttemptLookup;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldLookup;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Rebuilds the life outcome of an attempt closed before {@code challenge_life_outcomes} existed.
 * It reads settlements, holds, ledgers and item transitions, and never writes. A closure is
 * reconstructed only when one rule of {@link #RULES} is proved by that evidence; anything else
 * stays unknown, never a guessed zero.
 */
@Component
@RequiredArgsConstructor
@SuppressWarnings("PMD.CommentSize")
class HistoricalLifeOutcomeResolver {

    /** Release reasons that close an attempt. */
    private static final Set<LifeHoldReleaseReason> CLOSURE_HOLD_REASONS = Set.of(
            LifeHoldReleaseReason.CHALLENGE_APPROVED,
            LifeHoldReleaseReason.SHIELD_APPLIED,
            LifeHoldReleaseReason.CHALLENGE_ABORTED);

    /** The reconstructable closures, in the order they are tried. */
    private static final List<Rule> RULES = List.of(
            new Rule(ChallengeClosureType.ABORTED, null, null,
                    evidence -> evidence.lifeEntries().isEmpty()
                            && holdReleasedAs(evidence, LifeHoldReleaseReason.CHALLENGE_ABORTED),
                    ChallengeLifeSettlementStatus.ABORTED, 0, ChallengeLifeOutcomeReason.CHALLENGE_ABORTED),
            new Rule(ChallengeClosureType.COMPLETED, ChallengeType.NORMAL, AttemptStatus.DISAPPROVE,
                    evidence -> singleEntry(evidence, LifeMovementType.CHALLENGE_DEDUCT, -1)
                            && holdIs(evidence, LifeHoldStatus.COMMITTED),
                    ChallengeLifeSettlementStatus.SETTLED, -1, ChallengeLifeOutcomeReason.LIFE_DEDUCTED),
            new Rule(ChallengeClosureType.COMPLETED, ChallengeType.NORMAL, AttemptStatus.DISAPPROVE,
                    evidence -> evidence.lifeEntries().isEmpty()
                            && holdReleasedAs(evidence, LifeHoldReleaseReason.SHIELD_APPLIED)
                            && evidence.hasSpentItems().getAsBoolean(),
                    ChallengeLifeSettlementStatus.SETTLED, 0, ChallengeLifeOutcomeReason.SHIELD_APPLIED),
            new Rule(ChallengeClosureType.COMPLETED, ChallengeType.NORMAL, AttemptStatus.APPROVED,
                    evidence -> evidence.lifeEntries().isEmpty() && evidence.hold().isEmpty(),
                    ChallengeLifeSettlementStatus.SETTLED, 0, ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE),
            new Rule(ChallengeClosureType.COMPLETED, ChallengeType.NORMAL, AttemptStatus.APPROVED,
                    evidence -> evidence.lifeEntries().isEmpty()
                            && holdReleasedAs(evidence, LifeHoldReleaseReason.CHALLENGE_APPROVED),
                    ChallengeLifeSettlementStatus.SETTLED, 0, ChallengeLifeOutcomeReason.APPROVED_NO_LIFE_CHANGE),
            new Rule(ChallengeClosureType.COMPLETED, ChallengeType.LIVES, AttemptStatus.APPROVED,
                    evidence -> singleEntry(evidence, LifeMovementType.CHALLENGE_RECOVERY_CREDIT, 1),
                    ChallengeLifeSettlementStatus.SETTLED, 1, ChallengeLifeOutcomeReason.LIFE_RECOVERED));

    /** settlement repository. */
    private final ChallengeSettlementRepository settlementRepository;
    /** revision repository. */
    private final ChallengeResultRevisionRepository revisionRepository;
    /** life hold of the attempt. */
    private final LifeHoldLookup lifeHolds;
    /** lives entries of the attempt. */
    private final LivesLedgerLookup livesLedger;
    /** phases of the coins entries of the attempt. */
    private final CoinsLedgerLookup coinsLedger;
    /** items of the attempt. */
    private final InventoryAttemptLookup items;

    /**
     * Baseline row for an attempt with no outcome row: the verified initial outcome when the
     * evidence proves it, an unknown one otherwise.
     * @param accountId account of the attempt
     * @param challengeId Motor attempt id
     * @param fallbackEventId event id used when there is no settlement row
     * @return the row to insert
     */
    ChallengeLifeOutcomeEntity baselineFor(UUID accountId, String challengeId, String fallbackEventId) {
        Optional<ChallengeSettlementEntity> settlementOpt = settlementRepository.findByAccountAndChallenge(
                accountId, challengeId);
        ChallengeClosureType closureType = settlementOpt.map(ChallengeSettlementEntity::getClosureType)
                .orElse(ChallengeClosureType.COMPLETED);
        String initialEventId = settlementOpt.map(ChallengeSettlementEntity::getEventId)
                .orElse(fallbackEventId);
        ChallengeLifeOutcomeSnapshot verified = settlementOpt
                .flatMap(settlement -> verifyInitialSettlement(accountId, challengeId, settlement))
                .orElse(null);
        if (verified != null) {
            return ChallengeLifeOutcomeEntity.fromHistoricalBaseline(
                    accountId,
                    challengeId,
                    closureType,
                    initialEventId,
                    verified.initialLifeDelta(),
                    verified.initialLifeReason(),
                    0);
        }
        int latestRevision = revisionRepository.findLatest(accountId, challengeId)
                .map(ChallengeResultRevisionEntity::getResultRevision).orElse(0);
        return ChallengeLifeOutcomeEntity.fromHistoricalBaseline(
                accountId, challengeId, closureType, initialEventId, null, null, latestRevision);
    }

    /**
     * Snapshot of an attempt with no outcome row.
     * @param accountId account of the attempt
     * @param attemptId Motor attempt id
     * @return the reconstructed, unknown or not settled snapshot
     */
    ChallengeLifeOutcomeSnapshot resolve(UUID accountId, String attemptId) {
        Optional<ChallengeSettlementEntity> settlementOpt = settlementRepository.findByAccountAndChallenge(
                accountId, attemptId);
        List<LivesLedgerEntryEntity> lifeEntries = livesLedger.findAttemptEntries(accountId, attemptId);
        Set<TransactionPhase> coinPhases = coinsLedger.phasesOf(accountId, attemptId);
        Optional<ChallengeResultRevisionEntity> latestRevision = revisionRepository.findLatest(
                accountId, attemptId);
        List<UUID> restoredItems = items.findRestoredItemIds(accountId, attemptId);
        boolean reversed = hasReversalTrace(lifeEntries, coinPhases, restoredItems);

        if (settlementOpt.isEmpty()) {
            Optional<LifeHoldEntity> holdOpt = lifeHolds.findOfAttempt(accountId, attemptId);
            boolean closedHold = holdOpt.filter(HistoricalLifeOutcomeResolver::isClosedByAttemptSettlement)
                    .isPresent();
            boolean hasAnyHistoricalTrace = !lifeEntries.isEmpty()
                    || !coinPhases.isEmpty()
                    || latestRevision.isPresent()
                    || !restoredItems.isEmpty()
                    || !items.findClosureSpentItemIds(accountId, attemptId).isEmpty()
                    || closedHold;
            if (hasAnyHistoricalTrace) {
                return ChallengeLifeOutcomeSnapshot.unknown(
                        null,
                        reversed,
                        latestRevision.map(ChallengeResultRevisionEntity::getResultRevision).orElse(null),
                        latestRevision.map(ChallengeResultRevisionEntity::getEventId).orElse(null),
                        null);
            }
            return ChallengeLifeOutcomeSnapshot.notSettled();
        }

        ChallengeSettlementEntity settlement = settlementOpt.get();
        boolean hasAdjustments = latestRevision.isPresent()
                || hasLifeAdjustment(lifeEntries)
                || coinPhases.contains(TransactionPhase.FIX);
        if (reversed || hasAdjustments) {
            int revision = latestRevision.map(ChallengeResultRevisionEntity::getResultRevision).orElse(0);
            String correlation = latestRevision.map(ChallengeResultRevisionEntity::getEventId)
                    .orElse(settlement.getEventId());
            return ChallengeLifeOutcomeSnapshot.unknown(
                    settlement.getClosureType(), reversed, revision, correlation, settlement.getEventId());
        }

        return verifyInitialSettlement(accountId, attemptId, settlement)
                .orElseGet(() -> ChallengeLifeOutcomeSnapshot.unknown(
                        settlement.getClosureType(), false, 0, settlement.getEventId(), settlement.getEventId()));
    }

    /**
     * Reconstructs a historical settlement only when both the settlement row and positive
     * corroborating evidence in holds/ledgers/transitions prove the complete outcome without
     * any unversioned revision or reversal.
     * @param accountId account of the attempt
     * @param attemptId Motor attempt id
     * @param settlement closure row of the attempt
     * @return the reconstructed snapshot, or empty when the evidence is not conclusive
     */
    private Optional<ChallengeLifeOutcomeSnapshot> verifyInitialSettlement(
            UUID accountId, String attemptId, ChallengeSettlementEntity settlement) {
        if (revisionRepository.findLatest(accountId, attemptId).isPresent()) {
            return Optional.empty();
        }
        List<LivesLedgerEntryEntity> lifeEntries = livesLedger.findAttemptEntries(accountId, attemptId);
        Set<TransactionPhase> coinPhases = coinsLedger.phasesOf(accountId, attemptId);
        List<UUID> restoredItems = items.findRestoredItemIds(accountId, attemptId);
        if (hasReversalTrace(lifeEntries, coinPhases, restoredItems) || hasLifeAdjustment(lifeEntries)) {
            return Optional.empty();
        }
        Evidence evidence = new Evidence(
                lifeEntries,
                lifeHolds.findOfAttempt(accountId, attemptId),
                () -> !items.findClosureSpentItemIds(accountId, attemptId).isEmpty());
        return RULES.stream()
                .filter(rule -> rule.appliesTo(settlement))
                .filter(rule -> rule.proof().test(evidence))
                .findFirst()
                .map(rule -> confirmed(rule, settlement.getEventId()));
    }

    private static ChallengeLifeOutcomeSnapshot confirmed(Rule rule, String eventId) {
        return new ChallengeLifeOutcomeSnapshot(
                rule.status(),
                rule.closure(),
                false,
                1,
                0,
                eventId,
                eventId,
                rule.delta(),
                rule.reason(),
                rule.delta(),
                rule.delta(),
                rule.reason());
    }

    private static boolean singleEntry(Evidence evidence, LifeMovementType type, int quantity) {
        return evidence.lifeEntries().size() == 1
                && evidence.lifeEntries().get(0).getMovementType() == type
                && evidence.lifeEntries().get(0).getQuantity() == quantity;
    }

    private static boolean holdIs(Evidence evidence, LifeHoldStatus status) {
        return evidence.hold().isPresent() && evidence.hold().get().getStatus() == status;
    }

    private static boolean holdReleasedAs(Evidence evidence, LifeHoldReleaseReason reason) {
        return holdIs(evidence, LifeHoldStatus.RELEASED)
                && evidence.hold().get().getReleaseReason() == reason;
    }

    // Each movement type states its phase (FIX for a rectification, UNDO for a reversal), so a
    // new type of lives or coins is classified in its own domain (#519, ARQ-02).
    private static boolean hasReversalTrace(
            List<LivesLedgerEntryEntity> lifeEntries,
            Set<TransactionPhase> coinPhases,
            List<UUID> restoredItems) {
        return lifeEntries.stream().anyMatch(e -> e.getMovementType().transactionPhase() == TransactionPhase.UNDO)
                || coinPhases.contains(TransactionPhase.UNDO)
                || !restoredItems.isEmpty();
    }

    private static boolean hasLifeAdjustment(List<LivesLedgerEntryEntity> lifeEntries) {
        return lifeEntries.stream().anyMatch(e -> e.getMovementType().transactionPhase() == TransactionPhase.FIX);
    }

    private static boolean isClosedByAttemptSettlement(LifeHoldEntity hold) {
        return hold.getStatus() == LifeHoldStatus.COMMITTED
                || (hold.getStatus() == LifeHoldStatus.RELEASED
                && hold.getReleaseReason() != null
                && CLOSURE_HOLD_REASONS.contains(hold.getReleaseReason()));
    }

    /**
     * What a closure must prove to be reconstructed. A rule applies to one kind of closure
     * (type and verdict are null for an abort) and says what the life outcome was.
     * @param closure how the attempt was closed
     * @param type challenge type it applies to, null for any
     * @param verdict verdict it applies to, null for any
     * @param proof the evidence that has to hold
     * @param status status of the reconstructed outcome
     * @param delta life delta of the reconstructed outcome
     * @param reason reason of the reconstructed outcome
     */
    private record Rule(ChallengeClosureType closure, ChallengeType type, AttemptStatus verdict,
                        Predicate<Evidence> proof, ChallengeLifeSettlementStatus status, int delta,
                        ChallengeLifeOutcomeReason reason) {

        boolean appliesTo(ChallengeSettlementEntity settlement) {
            return closure == settlement.getClosureType()
                    && (type == null || type == settlement.getChallengeType())
                    && (verdict == null || verdict == settlement.getVerdict());
        }
    }

    /**
     * What is known about the attempt besides its settlement row.
     * @param lifeEntries lives ledger entries of the attempt
     * @param hold life hold of the attempt, if any
     * @param hasSpentItems tells, only when asked, whether the closure spent an item
     */
    private record Evidence(List<LivesLedgerEntryEntity> lifeEntries, Optional<LifeHoldEntity> hold,
                            BooleanSupplier hasSpentItems) {
    }
}
