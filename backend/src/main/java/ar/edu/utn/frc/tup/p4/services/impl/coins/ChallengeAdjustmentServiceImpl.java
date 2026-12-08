package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.AdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidLedgerAmountException;
import ar.edu.utn.frc.tup.p4.services.coins.ChallengeAdjustmentService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Writes the adjustment of a rectified attempt. The delta is computed by the
 * caller from what the ledger holds; this service only checks the reservations
 * and writes: entry first, balance after the check, so a refused debit leaves
 * everything untouched.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.writer.enabled", havingValue = "true", matchIfMissing = false)
public class ChallengeAdjustmentServiceImpl implements ChallengeAdjustmentService {

    /** Account locking, activity check and balance update. */
    private final CoinsAccountPort accountPort;

    /** Ledger writer that records the entry and its event. */
    private final LedgerWriteService ledgerWriteService;

    /** {@inheritDoc} */
    @Override
    public CoinsLedgerEntryEntity applyAdjustment(UUID accountId, String challengeId, BigDecimal delta,
                                                  int resultRevision) {
        if (delta == null || delta.signum() == 0) {
            throw new InvalidLedgerAmountException("An adjustment cannot be zero");
        }
        CoinsAccountHandle account = accountPort.lockById(accountId);
        account.requireActive();
        BigDecimal resultingBalance = account.getTotalBalance().add(delta);
        if (delta.signum() < 0) {
            requirePendingHoldsStayCovered(account, resultingBalance);
        }
        CoinMovementType type = delta.signum() > 0 ? CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT
                : CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT;
        LedgerEntryDraft draft = new LedgerEntryDraft(UUID.randomUUID(), accountId, delta, resultingBalance,
                type, challengeId, null, null, null, null, SystemActor.SYSTEM_USER_ID, resultRevision);
        return ledgerWriteService.post(account, draft);
    }

    // Pending holds must stay covered, the same rule as the reversal (PR #14).
    private static void requirePendingHoldsStayCovered(CoinsAccountHandle account, BigDecimal resultingBalance) {
        if (account.wouldUncoverReservedBalance(resultingBalance)) {
            throw new AdjustmentBlockedByPendingHoldsException(account.getAccountId(), resultingBalance,
                    account.getReservedBalance());
        }
    }
}
