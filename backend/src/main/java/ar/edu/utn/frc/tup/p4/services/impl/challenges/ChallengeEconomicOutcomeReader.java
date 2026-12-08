package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AccountNow;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptEffect;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeEconomicOutcomeResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.CoinsEffect;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EffectStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ItemEffectEntry;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ItemsEffect;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LivesEffect;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import ar.edu.utn.frc.tup.p4.dtos.inventory.AttemptItemTransition;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.coins.ChallengeCoinsQueryService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

/**
 * Reads what an attempt did to lives, coins and items, and the current
 * account, in one read-only REPEATABLE_READ transaction: a concurrent
 * rectification or reversal is seen whole or not at all. No network calls.
 */
@Component
@SuppressWarnings("PMD.CommentSize")
public class ChallengeEconomicOutcomeReader {

    /** max identifier length. */
    private static final int MAX_IDENTIFIER_LENGTH = 36;
    /** Instant of the transitions migration, used when the setting is blank. */
    private static final String DEFAULT_EVIDENCE_SINCE = "2026-10-20T14:57:53";

    /** account access. */
    private final AccountAccessService accountAccessService;
    /** life outcome. */
    private final ChallengeLifeOutcomeService lifeOutcomeService;
    /** closure registry. */
    private final ChallengeSettlementService settlementService;
    /** coins ledger reads. */
    private final ChallengeCoinsQueryService coinsQueryService;
    /** item transition reads. */
    private final InventoryItemTransitionService itemTransitionService;
    /** time source; the system clock when the context has none. */
    private final ObjectProvider<Clock> clockProvider;
    /** closures before this instant have no complete item history. */
    private final LocalDateTime itemsEvidenceSince;

    /**
     * Builds the reader.
     * @param accounts account access
     * @param lifeOutcomes life outcome snapshots
     * @param settlements closure registry
     * @param coinsQuery coins ledger reads
     * @param itemTransitions item transition reads
     * @param clocks time source
     * @param evidenceSince ISO date time since which transitions exist; blank uses the default
     */
    public ChallengeEconomicOutcomeReader(AccountAccessService accounts,
            ChallengeLifeOutcomeService lifeOutcomes, ChallengeSettlementService settlements,
            ChallengeCoinsQueryService coinsQuery, InventoryItemTransitionService itemTransitions,
            ObjectProvider<Clock> clocks,
            @Value("${app.challenges.items-evidence-since:" + DEFAULT_EVIDENCE_SINCE + "}")
            String evidenceSince) {
        this.accountAccessService = accounts;
        this.lifeOutcomeService = lifeOutcomes;
        this.settlementService = settlements;
        this.coinsQueryService = coinsQuery;
        this.itemTransitionService = itemTransitions;
        this.clockProvider = clocks;
        // A variable defined but empty reaches here as "", not as a missing one.
        this.itemsEvidenceSince = LocalDateTime.parse(
                evidenceSince == null || evidenceSince.isBlank() ? DEFAULT_EVIDENCE_SINCE : evidenceSince.trim());
    }

    /**
     * Reads the outcome without the PAR-12 maximum, added after the commit.
     * @param key student and course cohort key
     * @param attemptId challenge attempt identifier
     * @return the response with max_lives null
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ChallengeEconomicOutcomeResponse read(AccountKey key, String attemptId) {
        validateAttemptId(attemptId);
        StudentAccount account = accountAccessService.findByKey(key);
        UUID accountId = account.getAccountId();
        ChallengeLifeOutcomeSnapshot snapshot = lifeOutcomeService.readSnapshot(accountId, attemptId);
        boolean hasOutcomeRow = snapshot.reversed()
                && lifeOutcomeService.hasOutcomeRow(accountId, attemptId);
        Optional<LocalDateTime> closedAt = snapshot.settlementStatus() == ChallengeLifeSettlementStatus.NOT_SETTLED
                ? Optional.empty()
                : settlementService.findClosureDatetime(accountId, attemptId);
        EffectStatus rest = restStatus(snapshot, closedAt);
        AttemptEffect effect = new AttemptEffect(
                lives(snapshot),
                coins(rest, reversalCovered(snapshot, hasOutcomeRow), accountId, attemptId),
                items(rest, closedAt, accountId, attemptId));
        Instant observedAt = clockProvider.getIfAvailable(Clock::systemUTC).instant();
        AccountNow now = new AccountNow(observedAt, account.getCurrentLives(),
                account.getReservedLives(), null, account.getTotalBalance());
        return new ChallengeEconomicOutcomeResponse(key.studentId(), key.courseCohortId(), attemptId,
                snapshot.settlementStatus(), snapshot.closureType(), snapshot.reversed(),
                snapshot.outcomeVersion(), snapshot.resultRevision(),
                correlationOf(snapshot, hasOutcomeRow),
                snapshot.initialCorrelationId(), effect, now);
    }

    // A reversal with no outcome row happened before the table existed: no stored
    // event identifies it, so the correlation is unknown (null), never another one.
    private static String correlationOf(ChallengeLifeOutcomeSnapshot snapshot, boolean hasOutcomeRow) {
        boolean historicalReversal = snapshot.reversed() && !hasOutcomeRow;
        return historicalReversal ? null : snapshot.correlationId();
    }

    // Coins and items need a closure row of the attempt, not the life evidence.
    private static EffectStatus restStatus(ChallengeLifeOutcomeSnapshot snapshot, Optional<LocalDateTime> closedAt) {
        if (snapshot.settlementStatus() == ChallengeLifeSettlementStatus.NOT_SETTLED) {
            return EffectStatus.PENDING;
        }
        return closedAt.isPresent() ? EffectStatus.CONFIRMED : EffectStatus.UNKNOWN;
    }

    private static LivesEffect lives(ChallengeLifeOutcomeSnapshot snapshot) {
        return switch (snapshot.settlementStatus()) {
            case NOT_SETTLED -> LivesEffect.without(EffectStatus.PENDING);
            case UNKNOWN -> LivesEffect.without(EffectStatus.UNKNOWN);
            default -> new LivesEffect(EffectStatus.CONFIRMED, snapshot.netLifeDelta(), snapshot.lifeReason(),
                    snapshot.initialLifeDelta(), snapshot.initialLifeReason(), snapshot.lastLifeDelta());
        };
    }

    // Only a reversal by Motor that left its outcome row is fully known. A direct
    // ADMIN reversal (the channel is off by default) moves the coins and writes no
    // row; a reversed snapshot without a row is a historical one, and its reversal
    // may have come from either channel.
    private static boolean reversalCovered(ChallengeLifeOutcomeSnapshot snapshot, boolean hasOutcomeRow) {
        return snapshot.reversed() && hasOutcomeRow;
    }

    private CoinsEffect coins(EffectStatus status, boolean reversalCovered, UUID accountId, String attemptId) {
        if (status != EffectStatus.CONFIRMED) {
            return new CoinsEffect(status, null);
        }
        if (!reversalCovered && coinsQueryService.hasReversal(accountId, attemptId)) {
            return new CoinsEffect(EffectStatus.UNKNOWN, null);
        }
        return new CoinsEffect(status, coinsQueryService.sumNetAmount(accountId, attemptId));
    }

    // Transitions are recorded since itemsEvidenceSince: an older closure may have
    // spent a charge that left no row.
    private ItemsEffect items(EffectStatus status, Optional<LocalDateTime> closedAt, UUID accountId,
                             String attemptId) {
        if (status != EffectStatus.CONFIRMED) {
            return new ItemsEffect(status, null);
        }
        if (closedAt.filter(itemsEvidenceSince::isAfter).isPresent()) {
            return new ItemsEffect(EffectStatus.UNKNOWN, null);
        }
        List<AttemptItemTransition> rows = itemTransitionService.findAttemptEffectTransitions(accountId,
                attemptId);
        return new ItemsEffect(status, IntStream.range(0, rows.size())
                .mapToObj(index -> entry(index + 1, rows.get(index))).toList());
    }

    private static ItemEffectEntry entry(int sequence, AttemptItemTransition row) {
        return new ItemEffectEntry(sequence, row.createdDatetime(), row.itemId().toString(),
                row.itemName(), row.itemType(), row.itemEffect(), row.iconShape(), row.iconVariant(),
                row.transitionType().name(), row.chargeSpent(), row.remainingUsesAfter(),
                row.maxCharges(), row.resultRevision());
    }

    private static void validateAttemptId(String attemptId) {
        if (attemptId == null || attemptId.isBlank() || attemptId.length() > MAX_IDENTIFIER_LENGTH) {
            throw new BusinessException(
                    ApiErrorCode.INVALID_PARAMETER,
                    "attemptId must be a non-blank identifier of at most 36 characters");
        }
    }
}
