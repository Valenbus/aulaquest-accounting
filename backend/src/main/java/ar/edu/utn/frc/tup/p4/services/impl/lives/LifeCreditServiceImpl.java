package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.lives.LifeCreditService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.lives.RecoveryCreditResult;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Applies recovery-challenge life credits (RF-REC-04) inside the liquidation
 * transaction of the orchestrator: one life capped at the PAR-12 maximum, and
 * nothing is written at the maximum. Purchases (LIFE_PURCHASE_CREDIT) are
 * another flow, see docs/accounting-modelo.md 4.a.b.b. ChallengeAttemptSettler
 * writes the audit line, which needs the event producer (the actor).
 */
@Service
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lives.writer.enabled", havingValue = "true", matchIfMissing = false)
public class LifeCreditServiceImpl implements LifeCreditService {

    /** Account locking, activity check and life count update. */
    private final AccountAccessService accountAccessService;
    /** Effective PAR-12 of the cohort (maxLives), from Courses. */
    private final LifeParametersProvider lifeParametersProvider;
    /** Ledger writer that records the CHALLENGE_RECOVERY_CREDIT entry and its event. */
    private final LivesLedgerWriteService livesLedgerWriteService;

    /** Magnitud de un crédito de recuperación (RF-REC-04): 1 vida, truncada al máximo. */
    private static final int RECOVERY_CREDIT_QUANTITY = 1;

    /** {@inheritDoc} */
    @Override
    public RecoveryCreditResult applyRecoveryCredit(String eventId, UUID accountId, String challengeId) {
        log.debug("Applying recovery credit for event {}, account {}, challenge {}", eventId, accountId,
                challengeId);
        StudentAccount account = accountAccessService.lockById(accountId);
        account.requireActive();
        int currentLives = account.getCurrentLives();
        // Under the account lock: never calls Courses (see the handler).
        int maxLives = lifeParametersProvider.prefetched(account.getKey().courseCohortId()).maxLives();
        // Above the maximum is valid (the cohort maximum was lowered): credits 0.
        int delta = account.creditLives(RECOVERY_CREDIT_QUANTITY, maxLives);
        if (delta == 0) {
            return RecoveryCreditResult.atMaximum(currentLives, maxLives);
        }
        int livesAfter = currentLives + delta;
        accountAccessService.saveLocked(account);
        return RecoveryCreditResult.applied(livesLedgerWriteService.recordCreditEntry(accountId, delta,
                livesAfter, LifeMovementType.CHALLENGE_RECOVERY_CREDIT, challengeId,
                SystemActor.SYSTEM_USER_ID), currentLives, maxLives);
    }
}
