package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.ChestCoinPrize;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestCoinPrizeRejectionReason;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChestCoinPrizeWithoutPurchaseException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coins.ChestCoinPrizeService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Credits a chest coins prize (#419). One transaction in READ COMMITTED, like every flow that
 * locks the account and then reads: the event_id, the lock, the lookups and the entry. Two events
 * of one order with distinct event_id queue on the account lock and the second sees the prize of
 * the first; uq_coins_ledgers_chest_coin_prize is the second defense.
 *
 * <p>The checks, in this order: the account exists; the order already has its prize (answered as
 * done even if the student left since, like the minigame prize); the account is active; the order
 * charged a DIRECT_PURCHASE_DEBIT in it. A refused prize rolls the transaction back, so its
 * event_id stays free and reprocessing it from the DLT is possible.</p>
 */
@SuppressWarnings("PMD.CommentSize") // documents the order of the checks
public class ChestCoinPrizeServiceImpl implements ChestCoinPrizeService {

    /** Action of the audit lines of a chest coins prize. */
    static final String AUDIT_ACTION = "CHEST_COIN_PRIZE_CREDITED";

    /** Idempotency by event_id. */
    private final ProcessedEventRepository processedEvents;
    /** Account lookup, lock and balance. */
    private final CoinsAccountPort accountPort;
    /** Entries of the order. */
    private final CoinsLedgerRepository ledgerRepository;
    /** Writes the entry and its BALANCE_CREDITED in the same transaction. */
    private final LedgerWriteService ledgerWriteService;
    /** Audit lines of the prize. */
    private final AuditLogger auditLogger;
    /** Result of each prize, for Prometheus. */
    private final ChestCoinPrizeMetrics metrics;
    /** One prize in READ COMMITTED: the lookups see what the lock waited for. */
    private final TransactionTemplate creditTransaction;

    /**
     * Builds the service.
     * @param processedEventRepository idempotency by event_id
     * @param accounts account port
     * @param ledger ledger reads
     * @param ledgerWriter ledger writer
     * @param audit audit writer
     * @param prizeMetrics metrics of the prize
     * @param transactions transaction manager
     */
    public ChestCoinPrizeServiceImpl(ProcessedEventRepository processedEventRepository, CoinsAccountPort accounts,
                                     CoinsLedgerRepository ledger, LedgerWriteService ledgerWriter,
                                     AuditLogger audit, ChestCoinPrizeMetrics prizeMetrics,
                                     PlatformTransactionManager transactions) {
        this.processedEvents = processedEventRepository;
        this.accountPort = accounts;
        this.ledgerRepository = ledger;
        this.ledgerWriteService = ledgerWriter;
        this.auditLogger = audit;
        this.metrics = prizeMetrics;
        this.creditTransaction = new TransactionTemplate(transactions);
        this.creditTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** {@inheritDoc} */
    @Override
    public Result credit(String eventId, String eventType, String producer, ChestCoinPrize prize,
                         BigDecimal amount) {
        Optional<UUID> accountId = accountPort.findAccountIdByKey(prize.studentId(), prize.courseCohortId());
        if (accountId.isEmpty()) {
            return reject(ChestCoinPrizeRejectionReason.ACCOUNT_NOT_FOUND, null, eventId, producer, prize, amount);
        }
        Result result;
        try {
            result = creditTransaction.execute(status ->
                    apply(accountId.get(), eventId, eventType, producer, prize, amount));
        } catch (AccountNotFoundException missing) {
            return reject(ChestCoinPrizeRejectionReason.ACCOUNT_NOT_FOUND, null, eventId, producer, prize, amount);
        } catch (AccountInactiveException inactive) {
            return reject(ChestCoinPrizeRejectionReason.ACCOUNT_INACTIVE, accountId.get(), eventId, producer, prize,
                    amount);
        } catch (ChestCoinPrizeWithoutPurchaseException withoutPurchase) {
            return reject(ChestCoinPrizeRejectionReason.PURCHASE_NOT_FOUND, accountId.get(), eventId, producer,
                    prize, amount);
        }
        // After the commit: a rolled-back prize is never counted as applied.
        if (result.outcome() == Outcome.APPLIED) {
            metrics.applied();
        } else if (result.outcome() == Outcome.ALREADY_APPLIED) {
            metrics.alreadyApplied();
        }
        return result;
    }

    private Result apply(UUID accountId, String eventId, String eventType, String producer, ChestCoinPrize prize,
                         BigDecimal amount) {
        if (processedEvents.registerIfAbsent(eventId, eventType, producer) == 0) {
            return Result.of(Outcome.DUPLICATE);
        }
        CoinsAccountHandle account = accountPort.lockById(accountId);
        List<CoinsLedgerEntryEntity> orderEntries = ledgerRepository.findOrderEntries(accountId, prize.orderId());
        if (has(orderEntries, CoinMovementType.CHEST_COIN_PRIZE_CREDIT)) {
            return Result.of(Outcome.ALREADY_APPLIED);
        }
        account.requireActive();
        if (!has(orderEntries, CoinMovementType.DIRECT_PURCHASE_DEBIT)) {
            throw new ChestCoinPrizeWithoutPurchaseException(prize.orderId());
        }
        BigDecimal resultingBalance = account.getTotalBalance().add(amount);
        ledgerWriteService.post(account, new LedgerEntryDraft(UUID.randomUUID(), accountId, amount,
                resultingBalance, CoinMovementType.CHEST_COIN_PRIZE_CREDIT, prize.orderId(), null, null, null, null,
                SystemActor.SYSTEM_USER_ID, null));
        // record: the line leaves with the commit of the prize, never if it rolls back.
        auditLogger.record(AuditEvent.of(AUDIT_ACTION, actor(producer), AuditResult.SUCCESS)
                .accountId(accountId).reference(prize.orderId())
                .detail("eventId", eventId).detail("amount", amount).build());
        return Result.of(Outcome.APPLIED);
    }

    // recordNow: the prize transaction rolled back, or never opened. Without an account id when
    // there is none: the student, the course and the order say whose prize it was.
    private Result reject(ChestCoinPrizeRejectionReason reason, UUID accountId, String eventId, String producer,
                          ChestCoinPrize prize, BigDecimal amount) {
        AuditEvent.Builder line = AuditEvent.of(AUDIT_ACTION, actor(producer), AuditResult.REJECTED)
                .reference(prize.orderId()).reason(reason.name())
                .detail("eventId", eventId).detail("studentId", prize.studentId())
                .detail("courseId", prize.courseCohortId()).detail("amount", amount);
        if (accountId != null) {
            line.accountId(accountId);
        }
        auditLogger.recordNow(line.build());
        metrics.rejected(reason);
        return Result.rejected(reason);
    }

    private static boolean has(List<CoinsLedgerEntryEntity> entries, CoinMovementType type) {
        return entries.stream().anyMatch(entry -> entry.getMovementType() == type);
    }

    // Market sends the prize: the actor is the producer of the event.
    private static AuditActor actor(String producer) {
        return producer == null || producer.isBlank() ? AuditActor.system() : AuditActor.service(producer);
    }
}
