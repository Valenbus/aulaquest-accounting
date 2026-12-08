package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestRewardResponse;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChestAttemptConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChestRewardRejectedException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coins.ChestRewardService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Writes a chest reward. Two requests of one attempt queue on the account lock
 * and, in READ COMMITTED, the second sees the entry of the first. The unique
 * index on the attempt covers the same id used at once on two accounts: that
 * request gets the same conflict. The lookup does not filter by organization on
 * purpose, as the index: it only reveals that the id exists.
 */
@SuppressWarnings("PMD.CommentSize") // one @param per constructor parameter
@Service
@ConditionalOnProperty(name = "app.coins.writer.enabled", havingValue = "true", matchIfMissing = false)
public class ChestRewardServiceImpl implements ChestRewardService {

    /** Action of the audit lines of a chest reward. */
    private static final String AUDIT_ACTION = "CHEST_REWARD_CREDITED";
    /** Unique index with one credit per attempt_id in the whole table. */
    private static final String ATTEMPT_INDEX = "uq_coins_ledgers_chest_reward";

    /** Account locking, activity check and balance update. */
    private final CoinsAccountPort accountPort;
    /** Ledger writer that records the entry and its event. */
    private final LedgerWriteService ledgerWriteService;
    /** Finds the credit of an attempt. */
    private final CoinsLedgerRepository ledgerRepository;
    /** Writes the line of the credit. */
    private final AuditLogger auditLogger;
    /** One credit in READ COMMITTED: the lookup sees what the lock waited for. */
    private final TransactionTemplate creditTransaction;
    /** Largest reward of one attempt (app.coins.chest-reward.max-amount). */
    private final BigDecimal maxAmount;

    /**
     * Builds the service.
     * @param accounts account port
     * @param ledger ledger writer
     * @param repository ledger reads
     * @param audit audit writer
     * @param transactions transaction manager
     * @param maxReward largest reward of one attempt, positive, or no startup
     */
    public ChestRewardServiceImpl(CoinsAccountPort accounts, LedgerWriteService ledger,
                                  CoinsLedgerRepository repository, AuditLogger audit,
                                  PlatformTransactionManager transactions,
                                  @Value("${app.coins.chest-reward.max-amount:100000}") BigDecimal maxReward) {
        if (maxReward == null || maxReward.signum() <= 0) {
            throw new IllegalArgumentException("app.coins.chest-reward.max-amount has to be positive");
        }
        this.accountPort = accounts;
        this.ledgerWriteService = ledger;
        this.ledgerRepository = repository;
        this.auditLogger = audit;
        this.creditTransaction = new TransactionTemplate(transactions);
        this.creditTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.maxAmount = maxReward;
    }

    /** {@inheritDoc} */
    @Override
    public ChestRewardResponse credit(String studentId, String courseId, UUID attemptId, BigDecimal amount,
                                      String serviceId) {
        UUID accountId = accountPort.findAccountIdByKey(studentId, courseId)
                .orElseThrow(() -> new AccountNotFoundException(studentId, courseId));
        try {
            return creditTransaction.execute(status -> applyCredit(accountId, attemptId, amount, serviceId));
        } catch (DataIntegrityViolationException failure) {
            // Two first requests in two accounts: the lock is per account, so both
            // saw no credit and the index stopped one. Translated after the rollback.
            if (!isAttemptTaken(failure)) {
                throw failure;
            }
            ChestAttemptConflictException conflict = conflict(accountId, attemptId, amount, serviceId);
            conflict.initCause(failure);
            throw conflict;
        }
    }

    private ChestRewardResponse applyCredit(UUID accountId, UUID attemptId, BigDecimal amount, String serviceId) {
        CoinsAccountHandle account = accountPort.lockById(accountId);
        Optional<CoinsLedgerEntryEntity> existing = ledgerRepository.findChestReward(attemptId.toString());
        if (existing.isPresent()) {
            CoinsLedgerEntryEntity entry = existing.get();
            if (!entry.getAccountId().equals(accountId) || entry.getAmount().compareTo(amount) != 0) {
                throw conflict(accountId, attemptId, amount, serviceId);
            }
            return response(ChestRewardResponse.Status.ALREADY_APPLIED, entry, account);
        }
        // After the lookup: a retry confirms its credit even if the student left since.
        account.requireActive();
        // Both limits after the lookup too (#520, COIN-07): a retry of a reward
        // already credited still answers ALREADY_APPLIED.
        if (amount.compareTo(maxAmount) > 0) {
            throw rejected(accountId, attemptId, amount, serviceId, ApiErrorCode.CHEST_REWARD_AMOUNT_TOO_LARGE,
                    "The reward is above the limit of one chest reward");
        }
        BigDecimal resultingBalance = account.getTotalBalance().add(amount);
        if (resultingBalance.compareTo(CoinBalances.MAX) > 0) {
            // DECIMAL(12,2): without this check MySQL refuses the row and the answer is a 500.
            throw rejected(accountId, attemptId, amount, serviceId, ApiErrorCode.CHEST_REWARD_BALANCE_OVERFLOW,
                    "The balance would pass the maximum allowed");
        }
        CoinsLedgerEntryEntity entry = ledgerWriteService.post(account, new LedgerEntryDraft(UUID.randomUUID(),
                accountId, amount, resultingBalance, CoinMovementType.CHEST_REWARD_CREDIT, attemptId.toString(),
                null, null, null, null, SystemActor.SYSTEM_USER_ID, null));
        auditLogger.record(AuditEvent.of(AUDIT_ACTION, AuditActor.service(serviceId), AuditResult.SUCCESS)
                .accountId(accountId).reference(attemptId).detail("amount", amount).build());
        return response(ChestRewardResponse.Status.APPLIED, entry, account);
    }

    // recordNow: the credit rolls back. Never the account that owns the id.
    private ChestAttemptConflictException conflict(UUID accountId, UUID attemptId, BigDecimal amount,
                                                   String serviceId) {
        auditLogger.recordNow(AuditEvent.of(AUDIT_ACTION, AuditActor.service(serviceId), AuditResult.REJECTED)
                .accountId(accountId).reference(attemptId).reason("ATTEMPT_ALREADY_USED")
                .detail("amount", amount).build());
        return new ChestAttemptConflictException();
    }

    // recordNow: the credit rolls back. The reason is the code without its prefix.
    private ChestRewardRejectedException rejected(UUID accountId, UUID attemptId, BigDecimal amount,
                                                  String serviceId, ApiErrorCode cause, String message) {
        auditLogger.recordNow(AuditEvent.of(AUDIT_ACTION, AuditActor.service(serviceId), AuditResult.REJECTED)
                .accountId(accountId).reference(attemptId).reason(cause.name())
                .detail("amount", amount).build());
        return new ChestRewardRejectedException(cause, message);
    }

    private static boolean isAttemptTaken(DataIntegrityViolationException failure) {
        String cause = failure.getMostSpecificCause().getMessage();
        return cause != null && cause.toLowerCase(Locale.ROOT).contains(ATTEMPT_INDEX);
    }

    private static ChestRewardResponse response(ChestRewardResponse.Status status, CoinsLedgerEntryEntity entry,
                                                CoinsAccountHandle account) {
        return new ChestRewardResponse(status, entry.getId().toString(), entry.getSourceReferenceId(),
                account.getStudentId(), account.getCourseCohortId(), entry.getAmount(), entry.getBalanceAfter(),
                entry.getCreatedDatetime());
    }
}
