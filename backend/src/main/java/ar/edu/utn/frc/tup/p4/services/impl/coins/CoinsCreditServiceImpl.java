package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChallengeCreditAlreadyAppliedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidChallengeCreditAmountException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Applies challenge credits inside person 7's liquidation transaction. Rewards,
 * multiplicators, streaks and missions are out of scope: the awarded value is
 * validated as a positive magnitude, never recomputed here.
 */
@Service
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.writer.enabled", havingValue = "true", matchIfMissing = false)
public class CoinsCreditServiceImpl implements CoinsCreditService {

    /** Account locking, activity check and balance update of person 1. */
    private final CoinsAccountPort accountPort;
    /** Ledger writer that records the CHALLENGE_CREDIT entry and its event. */
    private final LedgerWriteService ledgerWriteService;
    /** Coins ledger read, to know whether the attempt already credited. */
    private final CoinsLedgerRepository coinsLedgerRepository;
    /** Counts credited, rejected and already settled credits. */
    private final CoinsCreditMetrics metrics;

    /** {@inheritDoc} */
    @Override
    public CoinsLedgerEntryEntity applyChallengeCredit(String eventId, UUID accountId, String challengeId,
                                                       BigDecimal coinsAwarded) {
        return applyChallengeCredit(eventId, accountId, challengeId, coinsAwarded, BigDecimal.ZERO);
    }

    /** {@inheritDoc} */
    @Override
    public CoinsLedgerEntryEntity applyChallengeCredit(String eventId, UUID accountId, String challengeId,
                                                       BigDecimal coinsAwarded, BigDecimal bonusCoins) {
        requireCreditAmount(coinsAwarded);
        requireBonusAmount(coinsAwarded, bonusCoins);
        log.debug("Applying challenge credit for event {}, account {}, challenge {}", eventId, accountId,
                challengeId);
        CoinsAccountHandle account = accountPort.lockById(accountId);
        account.requireActive();
        // After the lock on purpose: two simultaneous events of the same attempt
        // queue here, and the second one sees the credit the first committed.
        if (coinsLedgerRepository.existsChallengeCredit(accountId, challengeId)) {
            metrics.alreadySettled();
            throw new ChallengeCreditAlreadyAppliedException(accountId, challengeId);
        }
        // The bonus is part of the total, not on top: the credit is the rest.
        // If the bonuses are the whole amount, only the bonus entry is written.
        BigDecimal base = coinsAwarded.subtract(bonusCoins);
        CoinsLedgerEntryEntity entry = base.signum() > 0
                ? post(account, challengeId, base, CoinMovementType.CHALLENGE_CREDIT) : null;
        if (bonusCoins.signum() > 0) {
            // Read the balance again: the first entry already moved it.
            CoinsLedgerEntryEntity bonus = post(account, challengeId, bonusCoins,
                    CoinMovementType.CHALLENGE_BONUS_CREDIT);
            entry = entry == null ? bonus : entry;
        }
        metrics.credited();
        return entry;
    }

    private CoinsLedgerEntryEntity post(CoinsAccountHandle account, String challengeId, BigDecimal amount,
                                        CoinMovementType type) {
        return ledgerWriteService.post(account, new LedgerEntryDraft(UUID.randomUUID(),
                account.getAccountId(), amount, account.getTotalBalance().add(amount),
                type, challengeId, null, null, null, null,
                SystemActor.SYSTEM_USER_ID, null));
    }

    // The bonuses are a part of the amount: zero or more, never more than the total.
    private void requireBonusAmount(BigDecimal coinsAwarded, BigDecimal bonusCoins) {
        if (bonusCoins == null || bonusCoins.signum() < 0 || bonusCoins.compareTo(coinsAwarded) > 0) {
            metrics.rejected();
            throw new InvalidChallengeCreditAmountException(
                    "Bonus amount must be between zero and the credit, received: " + bonusCoins);
        }
    }

    private void requireCreditAmount(BigDecimal coinsAwarded) {
        if (coinsAwarded == null || coinsAwarded.compareTo(BigDecimal.ZERO) <= 0) {
            metrics.rejected();
            throw new InvalidChallengeCreditAmountException(
                    "Challenge credit amount must be a positive magnitude, received: " + coinsAwarded);
        }
    }
}
