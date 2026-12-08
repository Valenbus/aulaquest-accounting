package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesAdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.NoLifeToTakeException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.lives.LifeAdjustmentService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes the life movements of a rectified attempt. The PAR-12 maximum is read
 * with {@code prefetched}, under the account lock, so Courses is never called
 * here: the handler asked for it before the transaction.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lives.writer.enabled", havingValue = "true", matchIfMissing = false)
public class LifeAdjustmentServiceImpl implements LifeAdjustmentService {

    /** Lives that one lost life, or one recovery, moves. */
    private static final int ONE_LIFE = 1;

    /** Account access: lock, activity and counters. */
    private final AccountAccessService accountAccessService;

    /** Effective PAR-12 of the cohort, prefetched by the handler. */
    private final LifeParametersProvider lifeParametersProvider;

    /** Ledger writer that records the entry and its event. */
    private final LivesLedgerWriteService livesLedgerWriteService;

    /** Reads of the ledger: the entries of the attempt. */
    private final LivesLedgerRepository ledgerRepository;

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean hasLostLife(UUID accountId, String challengeId) {
        return ledgerRepository.findLatestLossEntry(accountId, challengeId)
                .map(LifeAdjustmentServiceImpl::isLossDebit)
                .orElse(false);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean hasWonRecoveredLife(UUID accountId, String challengeId) {
        return ledgerRepository.findLatestRecoveryEntry(accountId, challengeId)
                .map(entry -> isRecoveryCredit(entry) && entry.getQuantity() == ONE_LIFE)
                .orElse(false);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int loseLife(UUID accountId, String challengeId, int resultRevision) {
        StudentAccount account = lockActive(accountId);
        int current = account.getCurrentLives();
        // At zero lives there is nothing to take, but the loss still counts for the
        // ranking.
        int quantity = current > 0 ? -ONE_LIFE : 0;
        requireCovered(account, -quantity);
        account.debitLives(-quantity);
        account.countLifeLost();
        accountAccessService.saveLocked(account);
        livesLedgerWriteService.recordAdjustment(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_DEBIT, accountId,
                quantity, current + quantity, challengeId, resultRevision);
        return quantity;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int returnLostLife(UUID accountId, String challengeId, int resultRevision) {
        StudentAccount account = lockActive(accountId);
        Optional<LivesLedgerEntryEntity> latestLoss = ledgerRepository.findLatestLossEntry(accountId, challengeId);
        if (latestLoss.isEmpty() || !isLossDebit(latestLoss.get())) {
            log.error("CRITICAL: account {} has no loss debit to give back for attempt {}, latest entry: {}",
                    account.getAccountId(), challengeId, latestLoss.map(LivesLedgerEntryEntity::getMovementType)
                            .orElse(null));
            throw new IllegalStateException("account " + account.getAccountId()
                    + " has no loss debit to give back for attempt " + challengeId);
        }
        int current = account.getCurrentLives();
        // The account stops as critical if it never counted the loss.
        account.restoreLifeLost();
        // Never more than the loss took: a debit of zero gives back zero.
        int quantity = account.creditLives(Math.min(Math.abs(latestLoss.get().getQuantity()), ONE_LIFE),
                maxLives(account));
        accountAccessService.saveLocked(account);
        livesLedgerWriteService.recordAdjustment(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_CREDIT, accountId,
                quantity, current + quantity, challengeId, resultRevision);
        return quantity;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int takeRecoveredLife(UUID accountId, String challengeId, int resultRevision) {
        StudentAccount account = lockActive(accountId);
        int livesAfter = account.getCurrentLives() - ONE_LIFE;
        if (livesAfter < 0) {
            throw new NoLifeToTakeException(account.getAccountId());
        }
        requireCovered(account, ONE_LIFE);
        account.debitLives(ONE_LIFE);
        accountAccessService.saveLocked(account);
        livesLedgerWriteService.recordAdjustment(LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT, accountId,
                -ONE_LIFE, livesAfter, challengeId, resultRevision);
        return -ONE_LIFE;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int grantRecoveredLife(UUID accountId, String challengeId, int resultRevision) {
        StudentAccount account = lockActive(accountId);
        int current = account.getCurrentLives();
        int quantity = account.creditLives(ONE_LIFE, maxLives(account));
        accountAccessService.saveLocked(account);
        livesLedgerWriteService.recordAdjustment(LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT, accountId,
                quantity, current + quantity, challengeId, resultRevision);
        return quantity;
    }

    private static boolean isLossDebit(LivesLedgerEntryEntity entry) {
        return entry.getMovementType() == LifeMovementType.CHALLENGE_DEDUCT
                || entry.getMovementType() == LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_DEBIT;
    }

    private static boolean isRecoveryCredit(LivesLedgerEntryEntity entry) {
        return entry.getMovementType() == LifeMovementType.CHALLENGE_RECOVERY_CREDIT
                || entry.getMovementType() == LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT;
    }

    private StudentAccount lockActive(UUID accountId) {
        StudentAccount account = accountAccessService.lockById(accountId);
        account.requireActive();
        return account;
    }

    // The cohort maximum; the account truncates every credit at it.
    private int maxLives(StudentAccount account) {
        return lifeParametersProvider.prefetched(account.getKey().courseCohortId()).maxLives();
    }

    // The pending life holds must stay covered, the same rule as the reversal.
    private static void requireCovered(StudentAccount account, int taken) {
        if (account.wouldUncoverReservedLives(taken)) {
            throw new LivesAdjustmentBlockedByPendingHoldsException(account.getAccountId(),
                    account.getCurrentLives() - taken, account.getReservedLives());
        }
    }
}
