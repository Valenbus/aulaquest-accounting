package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalCompletedNotice;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRejectedNotice;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRequest;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinReversalEventType;
import ar.edu.utn.frc.tup.p4.dtos.coins.StoredCoinReversalReply;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.CoinReversalRejectedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.DuplicateReversalException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ExpectedAmountMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidReversalReasonException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.LedgerEntryNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalOfReversalNotAllowedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.UnauthorizedReversalActorException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coins.CoinReversalRequestHandler;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.UUID;

/**
 * Decoupled handler of {@code COIN_LEDGER_REVERSAL_REQUESTED}. It owns the transactions and
 * always answers the request: {@code COIN_LEDGER_REVERSAL_COMPLETED} or
 * {@code COIN_LEDGER_REVERSAL_REJECTED}, with {@code correlationId} = the request's eventId.
 *
 * <p>Attempt: one transaction with the idempotency registration, the reversal, the reply in
 * the outbox and the saved reply. A business rejection rolls that whole transaction back, so
 * the balance, the ledger and the idempotency row are untouched. Then a second, independent
 * transaction registers the request again and writes the rejection reply. Any other exception
 * is a technical failure: it propagates, so the transport retries and nothing is answered.</p>
 *
 * <p>A request already registered is never processed again: its saved reply is resent with
 * the same eventId, so the receiver deduplicates it.</p>
 *
 * <p>Both transactions are opened here, so the caller must not have one open: inside an outer
 * transaction the rejection would not be independent of the failed attempt (it would join a
 * rollback-only transaction and the request would never be answered). The code enforces it:
 * {@link #handle} fails fast with an
 * {@link org.springframework.transaction.IllegalTransactionStateException} if one is active,
 * before anything is written. The templates keep the default propagation on purpose:
 * {@code PROPAGATION_NEVER} would run without any transaction, and {@code REQUIRES_NEW} would
 * wait for the locks held by the suspended outer one. Nobody calls it inside one today (the
 * dispatcher and the inbound handler are not transactional).</p>
 *
 * <p>Both run in READ COMMITTED: the reversal looks for an existing reversal of the entry with
 * a locking read on a key that does not exist yet and then inserts it. In REPEATABLE READ that
 * read takes a gap lock, and two requests of different accounts in the same gap deadlock under
 * the multi-threaded common listener.</p>
 */
@Service
@Slf4j
@ConditionalOnProperty(name = "app.coins.reversal-handler.enabled", havingValue = "true", matchIfMissing = false)
@SuppressWarnings("PMD.CommentSize") // the class doc documents the transaction contract
public class CoinReversalRequestHandlerImpl implements CoinReversalRequestHandler {

    /** eventType recorded for idempotency. */
    private static final String EVENT_TYPE = CoinReversalEventType.COIN_LEDGER_REVERSAL_REQUESTED.name();
    /** eventType of the success reply. */
    private static final String COMPLETED_EVENT_TYPE = CoinReversalEventType.COIN_LEDGER_REVERSAL_COMPLETED.name();
    /** eventType of the rejection reply. */
    private static final String REJECTED_EVENT_TYPE = CoinReversalEventType.COIN_LEDGER_REVERSAL_REJECTED.name();
    /** Routing key validated by AggregateTopicResolver (accounting.events). */
    private static final String AGGREGATE_TYPE = AggregateTopicResolver.AGGREGATE_COINS_LEDGER;
    /** Separator of the studentId:courseId partition key. */
    private static final String PARTITION_SEPARATOR = ":";
    /** Audited action; the success line is written by LedgerReversalServiceImpl. */
    private static final String AUDIT_ACTION = "COINS_REVERSAL";
    /** Rows touched by a native idempotency statement that took effect. */
    private static final int ONE_ROW = 1;
    /**
     * Declared business exceptions and the reason each one publishes. Matched with isInstance and
     * unordered: the classes must stay unrelated by inheritance, or one could shadow another.
     */
    private static final Map<Class<? extends RuntimeException>, CoinLedgerReversalRejectionReason> REJECTIONS =
            Map.of(LedgerEntryNotFoundException.class, CoinLedgerReversalRejectionReason.LEDGER_ENTRY_NOT_FOUND,
                    DuplicateReversalException.class, CoinLedgerReversalRejectionReason.ALREADY_REVERSED,
                    ReversalOfReversalNotAllowedException.class,
                    CoinLedgerReversalRejectionReason.REVERSAL_OF_REVERSAL_NOT_ALLOWED,
                    InvalidReversalReasonException.class, CoinLedgerReversalRejectionReason.INVALID_REASON,
                    ExpectedAmountMismatchException.class,
                    CoinLedgerReversalRejectionReason.EXPECTED_AMOUNT_MISMATCH,
                    UnauthorizedReversalActorException.class, CoinLedgerReversalRejectionReason.NOT_AUTHORIZED,
                    AccountInactiveException.class, CoinLedgerReversalRejectionReason.ACCOUNT_STATE_NOT_ALLOWED,
                    ReversalBlockedByPendingHoldsException.class,
                    CoinLedgerReversalRejectionReason.REVERSAL_BLOCKED_BY_PENDING_HOLDS);

    /** Idempotency mirror of person 8; joins the transaction of each step. */
    private final ProcessedEventRepository idempotencyPort;
    /** Business logic that performs the actual reversal. */
    private final LedgerReversalService reversalService;
    /** Account reads needed to shape the replies. */
    private final CoinsAccountPort accountPort;
    /** Outbox of the coins domain, over person 8's writer. */
    private final OutboxEventPort outboxPort;
    /** Read-only lookup of the original entry, to address the replies. */
    private final CoinsLedgerRepository ledgerRepository;
    /** Opens each of the two independent transactions. */
    private final TransactionTemplate transactions;
    /** JSON serializer of the reply payloads and of the saved reply. */
    private final ObjectMapper objectMapper;
    /** Single writer of the accounting.audit line. */
    private final AuditLogger auditLogger;
    /** Counts how each request ended, after its transaction committed. */
    private final CoinsReversalMetrics metrics;

    /**
     * How one delivery of a request ended inside its transaction.
     */
    private enum Outcome {
        /** This delivery wrote the reply: completed, or the rejection. */
        ANSWERED,
        /** Repeated request: the saved reply went out again. */
        RESENT,
        /** Repeated request with nothing to resend (old saved shape). */
        IGNORED
    }

    /**
     * Wires the handler and its transaction template.
     * @param channel idempotency mirror of person 8 and outbox of the coins domain
     * @param reversals business logic that performs the reversal
     * @param accounts account reads needed to shape the replies
     * @param ledger read-only lookup of the original entry
     * @param transactionManager manager that opens each of the two transactions
     * @param mapper JSON serializer of the replies
     * @param observability audit line and metrics of each request
     */
    public CoinReversalRequestHandlerImpl(CoinReversalReplyChannel channel, LedgerReversalService reversals,
                                          CoinsAccountPort accounts, CoinsLedgerRepository ledger,
                                          PlatformTransactionManager transactionManager, ObjectMapper mapper,
                                          CoinReversalObservability observability) {
        this.idempotencyPort = channel.idempotency();
        this.reversalService = reversals;
        this.accountPort = accounts;
        this.outboxPort = channel.outbox();
        this.ledgerRepository = ledger;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.objectMapper = mapper;
        this.auditLogger = observability.audit();
        this.metrics = observability.metrics();
    }

    /** {@inheritDoc} */
    @Override
    public void handle(CoinLedgerReversalRequest request) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalTransactionStateException("The coins reversal handler opens its own "
                    + "transactions and must not be called inside one");
        }
        if (request.ledgerEntryId() == null) {
            // A request without its entry cannot even be answered (the reply carries the entry id):
            // it is malformed, so it goes to the DLT without retries instead of failing on a null later.
            throw new MalformedInboundEventException(EVENT_TYPE + " " + request.eventId()
                    + ": ledgerEntryId is required");
        }
        try {
            // No transaction is open here, so the commit already happened when this returns.
            Outcome outcome = transactions.execute(status -> attempt(request));
            if (outcome == Outcome.ANSWERED) {
                metrics.completed();
            } else if (outcome == Outcome.RESENT) {
                metrics.resent();
            }
        } catch (CoinReversalRejectedException rejection) {
            reject(request, rejection);
        }
    }

    private Outcome attempt(CoinLedgerReversalRequest request) {
        if (idempotencyPort.registerIfAbsent(request.eventId(), EVENT_TYPE, request.producer()) != ONE_ROW) {
            return resendSaved(request);
        }
        ReplyTarget target = targetOf(request.ledgerEntryId());
        CoinsLedgerEntryEntity reversal;
        try {
            reversal = reversalService.reverseTransaction(request.ledgerEntryId(), request.actorId(),
                    parseActorRole(request.actorRole()), request.description(), request.expectedAmount());
        } catch (RuntimeException failure) {
            throw asRejection(failure, target);
        }
        reply(request.eventId(), completedOf(request, reversal, target));
        return Outcome.ANSWERED;
    }

    /**
     * Answers a rejected request in its own transaction, or resends the saved reply if another
     * delivery already resolved it. The audit line is written after the commit, so a failed
     * commit leaves no line for a rejection that was never saved.
     * @param request the rejected request
     * @param rejection reason, detail and destination to publish
     */
    private void reject(CoinLedgerReversalRequest request, CoinReversalRejectedException rejection) {
        Outcome outcome = transactions.execute(status -> {
            if (idempotencyPort.registerIfAbsent(request.eventId(), EVENT_TYPE, request.producer()) != ONE_ROW) {
                return resendSaved(request);
            }
            CoinLedgerReversalRejectedNotice notice = new CoinLedgerReversalRejectedNotice(request.eventId(),
                    request.ledgerEntryId(), rejection.getReason(), rejection.getReason().getMessage());
            reply(request.eventId(), messageOf(REJECTED_EVENT_TYPE, rejection.getReplyAggregateId(),
                    rejection.getReplyPartitionKey(), notice));
            return Outcome.ANSWERED;
        });
        if (outcome == Outcome.ANSWERED) {
            // No transaction is open here, so the line is written right away. The
            // free-text description is never audited: it may carry personal data.
            audit(request, AuditResult.REJECTED, accountOf(request, rejection), rejection.getReason());
            metrics.rejected(rejection.getReason());
        } else if (outcome == Outcome.RESENT) {
            metrics.resent();
        }
    }

    private ActorRole parseActorRole(String rawRole) {
        try {
            return ActorRole.valueOf(rawRole);
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new UnauthorizedReversalActorException("Unrecognized actor role: " + rawRole, invalid);
        }
    }

    /**
     * Turns a declared business exception into a rejection; anything else stays technical.
     * @param failure exception thrown by the reversal
     * @param target where the reply of the request goes
     * @return the exception to throw, so the attempt transaction rolls back
     */
    private static RuntimeException asRejection(RuntimeException failure, ReplyTarget target) {
        for (Map.Entry<Class<? extends RuntimeException>, CoinLedgerReversalRejectionReason> rejection
                : REJECTIONS.entrySet()) {
            if (rejection.getKey().isInstance(failure)) {
                return new CoinReversalRejectedException(rejection.getValue(), failure.getMessage(), failure,
                        target.aggregateId(), target.partitionKey());
            }
        }
        return failure;
    }

    private OutboxMessage completedOf(CoinLedgerReversalRequest request, CoinsLedgerEntryEntity reversal,
                                           ReplyTarget target) {
        // The reversal succeeded, so the original entry exists and the target carries its account.
        CoinsAccountHandle account = target.account();
        CoinLedgerReversalCompletedNotice notice = new CoinLedgerReversalCompletedNotice(request.eventId(),
                reversal.getReversionOfId(), reversal.getId(), account.getStudentId(),
                account.getCourseCohortId(), reversal.getAmount(), reversal.getBalanceAfter());
        return messageOf(COMPLETED_EVENT_TYPE, target.aggregateId(), target.partitionKey(), notice);
    }

    /**
     * Where every reply about an entry goes. The aggregate id is the account,
     * like the rest of the COINS_LEDGER rows; the partition key is
     * studentId:courseId. If the entry does not exist there is no account, so
     * both are the entry id. Resolved once per attempt and reused by the
     * completed reply and by the rejection, which reads nothing of its own.
     * @param ledgerEntryId entry the request tries to reverse
     * @return the destination of the reply
     */
    private ReplyTarget targetOf(UUID ledgerEntryId) {
        return ledgerRepository.findById(ledgerEntryId)
                .map(entry -> {
                    CoinsAccountHandle account = accountPort.findById(entry.getAccountId());
                    return new ReplyTarget(entry.getAccountId().toString(),
                            account.getStudentId() + PARTITION_SEPARATOR + account.getCourseCohortId(), account);
                })
                .orElseGet(() -> new ReplyTarget(ledgerEntryId.toString(), ledgerEntryId.toString(), null));
    }

    /**
     * Destination of a reply.
     * @param aggregateId account id, or the entry id when the entry does not exist
     * @param partitionKey studentId:courseId, or the entry id when the entry does not exist
     * @param account account of the entry; null when the entry does not exist
     */
    private record ReplyTarget(String aggregateId, String partitionKey, CoinsAccountHandle account) {
    }

    private OutboxMessage messageOf(String eventType, String aggregateId, String partitionKey,
                                         Object payload) {
        return new OutboxMessage(UUID.randomUUID().toString(), AGGREGATE_TYPE, aggregateId, partitionKey,
                eventType, json(payload));
    }

    /**
     * Writes the reply to the outbox and saves it for redeliveries, in the current transaction.
     * @param requestEventId eventId of the request
     * @param message reply to publish
     */
    private void reply(String requestEventId, OutboxMessage message) {
        outboxPort.append(message);
        String saved = json(StoredCoinReversalReply.of(message));
        if (idempotencyPort.saveResultPayload(requestEventId, saved) != ONE_ROW) {
            throw new IllegalStateException("Coins reversal request " + requestEventId + " was not registered");
        }
    }

    private Outcome resendSaved(CoinLedgerReversalRequest request) {
        String requestEventId = request.eventId();
        String saved = idempotencyPort.findResultPayload(requestEventId).orElseThrow(() ->
                new IllegalStateException("Coins reversal request " + requestEventId
                        + " is registered without a reply"));
        try {
            JsonNode savedNode = objectMapper.readTree(saved);
            if (!savedNode.hasNonNull("aggregate_type")) {
                // Old shape, saved before the reply was published: nothing to
                // resend. Read as a tree, so it does not depend on the mapper
                // ignoring unknown properties.
                log.warn("COINS_REVERSAL request eventId={} already processed: its saved reply predates the "
                        + "published reply and is not resent", requestEventId);
                audit(request, AuditResult.DUPLICATE, null, null);
                return Outcome.IGNORED;
            }
            StoredCoinReversalReply reply = objectMapper.treeToValue(savedNode, StoredCoinReversalReply.class);
            if (!isComplete(reply)) {
                throw new IllegalStateException("Saved reply of coins reversal request " + requestEventId
                        + " is incomplete: it cannot be resent");
            }
            outboxPort.resend(reply.toMessage());
        } catch (JsonProcessingException unreadable) {
            throw new IllegalStateException("Saved reply of coins reversal request " + requestEventId
                    + " is unreadable", unreadable);
        }
        audit(request, AuditResult.DUPLICATE, null, null);
        return Outcome.RESENT;
    }

    /**
     * Audits how a request ended. Inside a transaction the line waits for the commit.
     * @param request the request
     * @param result how it ended
     * @param accountId account of the original entry, or null when unknown
     * @param reason rejection reason code, or null
     */
    private void audit(CoinLedgerReversalRequest request, AuditResult result, Object accountId, Object reason) {
        auditLogger.record(AuditEvent.of(AUDIT_ACTION, actorOf(request), result)
                .accountId(accountId)
                .reference(request.ledgerEntryId())
                .reason(reason)
                .detail("eventId", request.eventId())
                .build());
    }

    /**
     * The person the command names, with the role exactly as the payload declares it. A request
     * without actorId (rejected as NOT_AUTHORIZED) is audited with the service that sent it.
     * @param request the request
     * @return the actor of the audit line
     */
    private static AuditActor actorOf(CoinLedgerReversalRequest request) {
        if (request.actorId() != null) {
            return AuditActor.user(request.actorId().toString(), request.actorRole());
        }
        String producer = request.producer();
        return producer == null || producer.isBlank() ? AuditActor.system() : AuditActor.service(producer);
    }

    // The reply of an entry that does not exist is addressed by the entry id: there is no account.
    private static String accountOf(CoinLedgerReversalRequest request, CoinReversalRejectedException rejection) {
        String aggregateId = rejection.getReplyAggregateId();
        return request.ledgerEntryId().toString().equals(aggregateId) ? null : aggregateId;
    }

    private static boolean isComplete(StoredCoinReversalReply reply) {
        return reply.eventId() != null && reply.eventType() != null && reply.aggregateType() != null
                && reply.aggregateId() != null && reply.partitionKey() != null && reply.payload() != null;
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize coins reversal response", e);
        }
    }
}
