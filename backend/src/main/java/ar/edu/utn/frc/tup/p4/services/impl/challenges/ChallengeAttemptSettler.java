package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeLiquidationMetrics.Result;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryLateClosureService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeResolution;
import ar.edu.utn.frc.tup.p4.services.lives.LifeCreditService;
import ar.edu.utn.frc.tup.p4.services.lives.RecoveryCreditResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Settles one CHALLENGE_COMPLETED once the orchestrator has the account
 * locked and has checked the duplicates: coins, life and items, in a
 * fixed order. It runs in the transaction of the orchestrator and opens
 * none; the orchestrator also owns the idempotency and the answer to Motor.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true", matchIfMissing = false)
public class ChallengeAttemptSettler {

    /** Credit of the coins of an approved attempt. */
    private final CoinsCreditService coinsCreditService;

    /** Life holds: read of the hold and its resolution. */
    private final LifeHoldTransactionService lifeHoldTransactionService;

    /** Resolution of the items reserved by the attempt. */
    private final InventoryItemService inventoryItemService;

    /** Credit of the life of a recovery challenge. */
    private final LifeCreditService lifeCreditService;

    /** Audit lines about what Motor sent. */
    private final ChallengeFlagAuditor flags;

    /** Lines of the life lost and the life recovered, written with the commit. */
    private final AuditLogger auditLogger;

    /**
     * Items of a closure that arrived after the stale reservation job released the
     * reservation (#588): none is RESERVED any more.
     */
    private final InventoryLateClosureService lateItems;

    /**
     * Settles the attempt and returns the metric result together with the signed
     * effective life delta and reliable life outcome reason.
     * @param command closure of the attempt
     * @param accountId account already locked and active
     * @return settlement outcome including life delta and reason
     */
    SettledAttemptOutcome settleWithOutcome(ChallengeAttemptCommand command, UUID accountId) {
        flags.addLifeMismatch(command, accountId);
        flags.unreadableFlags(command, accountId);
        if (command.challengeType() == ChallengeType.LIVES) {
            flags.coinsIgnoredInRecovery(command, accountId);
            return recover(command, accountId);
        }
        return command.verdict() == AttemptStatus.APPROVED ? approve(command, accountId)
                : disapprove(command, accountId);
    }

    // Coins, then life (only with a hold), then items. The hold is always
    // released as CHALLENGE_APPROVED: a shield only acts on a disapproval.
    // A hold the stale reservation job released is settled late (#588): the
    // coins as always, the hold left as it is, the items from the registry.
    private SettledAttemptOutcome approve(ChallengeAttemptCommand command, UUID accountId) {
        String challengeId = command.challengeId();
        Optional<LifeHoldEntity> hold = findLifeHold(accountId, challengeId);
        boolean lifeReserved = hold.isPresent();
        boolean late = hold.filter(LifeHoldEntity::isReleasedAsStale).isPresent();
        if (lifeReserved && command.substractLife()) {
            flags.subtractLifeInApproved(command, accountId);
        }
        if (lifeReserved && command.challengeType() == ChallengeType.LLM) {
            flags.llmWithLifeAtStake(command, accountId);
        }
        // An LLM only gives XP: whatever amount Motor sends is not credited.
        if (command.challengeType() == ChallengeType.LLM) {
            flags.coinsIgnoredInLlm(command, accountId);
            log.info("LLM aprobado, challengeId={} de la cuenta {}: se liquida sin acreditar monedas",
                    challengeId, accountId);
        } else if (command.coinsAwarded() != null && command.coinsAwarded().signum() == 0) {
            // A zero configured by the teacher is valid: nothing to credit.
            // Null (no amount) and negative still go to the credit, which rejects.
            log.info("NORMAL aprobado con 0 monedas, challengeId={} de la cuenta {}: "
                    + "se liquida sin acreditar", challengeId, accountId);
        } else {
            creditCoins(command, accountId);
        }
        if (late) {
            approveLate(command, accountId, hold.get());
        } else {
            approveItemsAndHold(command, accountId, lifeReserved);
        }
        ChallengeLifeOutcomeReason reason = command.challengeType() == ChallengeType.LLM || !lifeReserved
                ? ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE
                : ChallengeLifeOutcomeReason.APPROVED_NO_LIFE_CHANGE;
        return new SettledAttemptOutcome(Result.APPROVED, 0, reason);
    }

    // Approved with the hold still PENDING (or no hold): shields kept, hold
    // released as CHALLENGE_APPROVED, reserved items resolved.
    private void approveItemsAndHold(ChallengeAttemptCommand command, UUID accountId, boolean lifeReserved) {
        String challengeId = command.challengeId();
        List<UUID> consumed = unspentShields(command, accountId, lifeReserved
                ? ChallengeFlagAuditor.SHIELD_KEPT_ATTEMPT_APPROVED
                : ChallengeFlagAuditor.SHIELD_KEPT_NO_LIFE_AT_STAKE);
        if (lifeReserved) {
            lifeHoldTransactionService.resolveLifeHold(command.eventId(), accountId, challengeId,
                    LifeResolution.CHALLENGE_APPROVED);
        }
        inventoryItemService.resolveReservedItemsForChallenge(accountId, challengeId, consumed,
                command.eventId(), command.producer());
    }

    // Approved after the stale release (#588): the hold stays as it is and
    // the items come from the registry; a shield is never spent here.
    private void approveLate(ChallengeAttemptCommand command, UUID accountId, LifeHoldEntity hold) {
        auditLateClosure(command, accountId, hold);
        List<UUID> spend = unspentReleasedShields(command, accountId, command.consumedItemIds(),
                ChallengeFlagAuditor.SHIELD_KEPT_ATTEMPT_APPROVED);
        lateItems.resolveReleasedItems(accountId, command.challengeId(), spend, command.eventId(),
                command.producer());
    }

    // The bonuses (#585) are a part of the total. They only split the credit in two
    // entries: whatever is wrong with them is audited and the attempt is credited as
    // before, never rejected. A null amount goes to the credit, which rejects it.
    private void creditCoins(ChallengeAttemptCommand command, UUID accountId) {
        BigDecimal coins = command.coinsAwarded();
        BigDecimal bonus = command.bonusCoins();
        if (command.bonusesUnreadable()) {
            flags.bonusesUnreadable(command, accountId);
        } else if (coins != null && bonus.compareTo(coins) > 0) {
            flags.bonusesExceedCoins(command, accountId);
            bonus = BigDecimal.ZERO;
        }
        if (coins == null || bonus.signum() == 0) {
            coinsCreditService.applyChallengeCredit(command.eventId(), accountId, command.challengeId(), coins);
        } else {
            coinsCreditService.applyChallengeCredit(command.eventId(), accountId, command.challengeId(), coins,
                    bonus);
        }
    }

    // Never credits coins. With a hold the shield (listed, reserved, effect
    // ABSORB_FAILURE) decides: SHIELD_APPLIED keeps the life, otherwise
    // CHALLENGE_FAILED takes it. Without a hold no life is at stake.
    private SettledAttemptOutcome disapprove(ChallengeAttemptCommand command, UUID accountId) {
        flags.coinsIgnoredInDisapproval(command, accountId);
        String challengeId = command.challengeId();
        Optional<LifeHoldEntity> found = findLifeHold(accountId, challengeId);
        if (found.filter(LifeHoldEntity::isReleasedAsStale).isPresent()) {
            return disapproveLate(command, accountId, found.get());
        }
        List<UUID> consumed = withoutPassOnlyItems(command, accountId);
        int lifeDelta = 0;
        ChallengeLifeOutcomeReason reason;
        if (found.isEmpty()) {
            consumed = unspentShields(command, accountId, consumed,
                    ChallengeFlagAuditor.SHIELD_KEPT_NO_LIFE_AT_STAKE);
            reason = ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE;
        } else if (command.challengeType() == ChallengeType.LLM) {
            consumed = releaseLlmHold(command, accountId, consumed);
            reason = ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE;
        } else {
            boolean shield = inventoryItemService.anyIsShield(accountId, challengeId, consumed);
            flags.subtractLifeMismatchOnDisapproval(command, accountId, shield);
            LifeHoldEntity hold = lifeHoldTransactionService.resolveLifeHold(command.eventId(), accountId,
                    challengeId, shield ? LifeResolution.SHIELD_APPLIED : LifeResolution.CHALLENGE_FAILED);
            if (!shield) {
                // Con record: sale con el commit del intento, y si la liquidacion falla no queda.
                auditLogger.record(LifeSettlementAuditEvents.lifeDeducted(command, accountId, hold));
                lifeDelta = -1;
                reason = ChallengeLifeOutcomeReason.LIFE_DEDUCTED;
            } else {
                reason = ChallengeLifeOutcomeReason.SHIELD_APPLIED;
            }
        }
        inventoryItemService.resolveReservedItemsForChallenge(accountId, challengeId, consumed,
                command.eventId(), command.producer());
        return new SettledAttemptOutcome(Result.DISAPPROVED, lifeDelta, reason);
    }

    // Decisions of #588. The stale reservation job released the hold and put the
    // items back in their row, so nothing is reserved: the items come from the
    // registry and spend a charge if they still can. A shield the attempt had
    // reserved and Motor listed saves the life if it spends one; otherwise the
    // life is taken from the free ones, or the entry is zero and the loss counts.
    // A LLM never costs a life. The hold stays RELEASED.
    private SettledAttemptOutcome disapproveLate(ChallengeAttemptCommand command, UUID accountId,
                                                 LifeHoldEntity hold) {
        String challengeId = command.challengeId();
        auditLateClosure(command, accountId, hold);
        List<UUID> listed = withoutReleasedPassOnlyItems(command, accountId);
        if (command.challengeType() == ChallengeType.LLM) {
            flags.llmWithLifeAtStake(command, accountId);
            List<UUID> spend = unspentReleasedShields(command, accountId, listed,
                    ChallengeFlagAuditor.SHIELD_KEPT_NO_LIFE_AT_STAKE);
            lateItems.resolveReleasedItems(accountId, challengeId, spend, command.eventId(), command.producer());
            return new SettledAttemptOutcome(Result.DISAPPROVED, 0, ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE);
        }
        List<UUID> shields = lateItems.findReleasedShields(accountId, challengeId, listed);
        // Against what Motor listed, before the spend: it cannot know that the
        // charge went meanwhile, so an unspendable shield is no error of Motor.
        flags.subtractLifeMismatchOnDisapproval(command, accountId, !shields.isEmpty());
        Set<UUID> spent = lateItems.resolveReleasedItems(accountId, challengeId, listed, command.eventId(),
                command.producer());
        if (shields.stream().anyMatch(spent::contains)) {
            return new SettledAttemptOutcome(Result.DISAPPROVED, 0, ChallengeLifeOutcomeReason.SHIELD_APPLIED);
        }
        int lifeDelta = lifeHoldTransactionService.chargeLifeAfterStaleRelease(accountId, challengeId);
        auditLogger.record(LifeSettlementAuditEvents.lifeDeducted(command, accountId, hold));
        // Like a rectification at zero lives: LIFE_DEDUCTED even with 0.
        return new SettledAttemptOutcome(Result.DISAPPROVED, lifeDelta, ChallengeLifeOutcomeReason.LIFE_DEDUCTED);
    }

    // With record: it goes out with the commit of the attempt.
    private void auditLateClosure(ChallengeAttemptCommand command, UUID accountId, LifeHoldEntity hold) {
        log.warn("Closure of attempt {} of account {} arrived after the stale reservation job released its"
                + " hold {}: it is settled late", command.challengeId(), accountId, hold.getId());
        auditLogger.record(LifeSettlementAuditEvents.lateClosure(command, accountId, hold));
    }

    // Like withoutPassOnlyItems, over the items the attempt reserved and released.
    private List<UUID> withoutReleasedPassOnlyItems(ChallengeAttemptCommand command, UUID accountId) {
        List<UUID> listed = command.consumedItemIds();
        List<UUID> kept = lateItems.findReleasedPassOnlyItems(accountId, command.challengeId(), listed);
        if (kept.isEmpty()) {
            return listed;
        }
        flags.passOnlyItemsKept(command, accountId, kept.size());
        return listed.stream().filter(id -> !kept.contains(id)).toList();
    }

    // Like unspentShields, over the items the attempt reserved and released.
    private List<UUID> unspentReleasedShields(ChallengeAttemptCommand command, UUID accountId, List<UUID> listed,
                                              String action) {
        List<UUID> shields = lateItems.findReleasedShields(accountId, command.challengeId(), listed);
        if (shields.isEmpty()) {
            return listed;
        }
        flags.shieldKept(command, accountId, action, shields.size());
        return listed.stream().filter(id -> !shields.contains(id)).toList();
    }

    // Approved: one life capped at the maximum, audited with or without entry.
    // Disapproved: a no-op. No coins, no items.
    private SettledAttemptOutcome recover(ChallengeAttemptCommand command, UUID accountId) {
        releaseRecoveryReservations(command, accountId);
        if (command.verdict() == AttemptStatus.APPROVED) {
            RecoveryCreditResult credit = lifeCreditService.applyRecoveryCredit(command.eventId(), accountId,
                    command.challengeId());
            if (credit.credited()) {
                auditLogger.record(LifeSettlementAuditEvents.recoveryCredited(command, accountId,
                        credit.entry().orElseThrow()));
                return new SettledAttemptOutcome(Result.RECOVERED, 1, ChallengeLifeOutcomeReason.LIFE_RECOVERED);
            }
            auditLogger.record(LifeSettlementAuditEvents.recoveryAtMaximum(command, accountId,
                    credit.currentLives(), credit.maxLives()));
            return new SettledAttemptOutcome(Result.RECOVERED, 0, ChallengeLifeOutcomeReason.RECOVERY_AT_MAXIMUM);
        }
        return new SettledAttemptOutcome(Result.RECOVERY_FAILED, 0, ChallengeLifeOutcomeReason.RECOVERY_FAILED);
    }

    // A recovery never reserves: a hold or reserved items are an error of Motor.
    // The hold is released as CHALLENGE_APPROVED (no life taken, like the LLM)
    // and the items go back to their row. The closure is not changed.
    private void releaseRecoveryReservations(ChallengeAttemptCommand command, UUID accountId) {
        String challengeId = command.challengeId();
        var found = lifeHoldTransactionService.findLifeHold(accountId, challengeId);
        boolean hold = found.isPresent();
        if (found.filter(LifeHoldEntity::isPending).isPresent()) {
            lifeHoldTransactionService.resolveLifeHold(command.eventId(), accountId, challengeId,
                    LifeResolution.CHALLENGE_APPROVED);
        }
        boolean items = !inventoryItemService.releaseReservedItemsForChallenge(accountId, challengeId).isEmpty();
        if (hold || items) {
            flags.livesWithLifeAtStake(command, accountId);
        }
    }

    // An LLM never starts with a life at stake: a hold on a disapproved LLM
    // is an error of Motor. The life is not taken (the hold is released as
    // CHALLENGE_APPROVED, no migration), the shield is kept and it is audited.
    private List<UUID> releaseLlmHold(ChallengeAttemptCommand command, UUID accountId, List<UUID> listed) {
        flags.llmWithLifeAtStake(command, accountId);
        lifeHoldTransactionService.resolveLifeHold(command.eventId(), accountId, command.challengeId(),
                LifeResolution.CHALLENGE_APPROVED);
        return unspentShields(command, accountId, listed, ChallengeFlagAuditor.SHIELD_KEPT_NO_LIFE_AT_STAKE);
    }

    // tpi-accounting#148: on a disapproval a listed item whose rule is
    // CONSUME_ON_PASS_ONLY leaves the list, goes back to its row with its
    // charges and is audited. Shields never match: they keep their own rule.
    private List<UUID> withoutPassOnlyItems(ChallengeAttemptCommand command, UUID accountId) {
        List<UUID> listed = command.consumedItemIds();
        List<UUID> kept = inventoryItemService.findReservedPassOnlyItems(accountId, command.challengeId(), listed);
        if (kept.isEmpty()) {
            return listed;
        }
        flags.passOnlyItemsKept(command, accountId, kept.size());
        return listed.stream().filter(id -> !kept.contains(id)).toList();
    }

    private List<UUID> unspentShields(ChallengeAttemptCommand command, UUID accountId, String action) {
        return unspentShields(command, accountId, command.consumedItemIds(), action);
    }

    // A shield only spends a charge on a disapproval with a life at stake: any
    // other listed shield leaves the list, goes back to its row and is audited.
    private List<UUID> unspentShields(ChallengeAttemptCommand command, UUID accountId, List<UUID> listed,
                                      String action) {
        List<UUID> shields = inventoryItemService.findReservedShields(accountId, command.challengeId(), listed);
        if (shields.isEmpty()) {
            return listed;
        }
        flags.shieldKept(command, accountId, action, shields.size());
        return listed.stream().filter(id -> !shields.contains(id)).toList();
    }

    // A hold in any state counts: resolveLifeHold rejects it if it is not
    // PENDING, unless the stale reservation job released it (#588). Without one
    // the attempt started with lifeAtStake = false: not an error.
    private Optional<LifeHoldEntity> findLifeHold(UUID accountId, String challengeId) {
        Optional<LifeHoldEntity> hold = lifeHoldTransactionService.findLifeHold(accountId, challengeId);
        if (hold.isEmpty()) {
            log.info("Sin life_hold para challengeId={} de la cuenta {}: no hubo vida en juego, se liquida sin vida",
                    challengeId, accountId);
        }
        return hold;
    }
}
