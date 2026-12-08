package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldEventType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldSyncResult;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldConfirmedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCreatedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldSyncRejectionException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldOrderTypeException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.CommandRejectedException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.StoredCommandReply;
import ar.edu.utn.frc.tup.p4.services.messaging.SyncReply;
import ar.edu.utn.frc.tup.p4.services.messaging.SyncReplyingCommand;
import ar.edu.utn.frc.tup.p4.services.messaging.SyncResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Objects;
import java.util.UUID;

/**
 * The synchronous (HTTP) path of the direct-purchase create and confirm commands.
 *
 * <p>Runs over the same transactions, idempotency, rejection mapping, audit and metrics
 * as {@link HoldCommandProcessor}, but saves the reply only as the idempotency answer:
 * no HOLD_* event reaches the outbox. Every rejection, including an order type other than
 * DIRECT_PURCHASE, is recorded under its request_id, so a retry gets the same answer.</p>
 */
// Maps the saved replies of both commands; the javadoc documents the HTTP contract.
@SuppressWarnings({"PMD.CouplingBetweenObjects", "PMD.CommentSize"})
public class HoldCommandSyncProcessor {

    /** Separator of the studentId:courseId partition key, as the processor writes it. */
    private static final String PARTITION_SEPARATOR = ":";

    /** The asynchronous processor, whose attempt, rejection and audit this path reuses. */
    private final HoldCommandProcessor processor;
    /** Transactions and idempotency of the commands. */
    private final CommandReplyProcessor commandReplies;
    /** Read-only lookup of the hold to confirm. */
    private final CoinHoldRepository holds;
    /** Account lookup scoped to the caller's organization. */
    private final AccountAccessService accounts;
    /** Reader of the saved replies. */
    private final ObjectMapper mapper;

    /**
     * Wires the collaborators.
     * @param holdCommandProcessor asynchronous processor reused for the attempt
     * @param commandReplyProcessor transactions and idempotency of the commands
     * @param holdRepository read-only hold lookup
     * @param accountAccess organization-scoped account lookup
     * @param objectMapper JSON reader of the saved replies
     */
    public HoldCommandSyncProcessor(HoldCommandProcessor holdCommandProcessor,
                                    CommandReplyProcessor commandReplyProcessor,
                                    CoinHoldRepository holdRepository, AccountAccessService accountAccess,
                                    ObjectMapper objectMapper) {
        this.processor = Objects.requireNonNull(holdCommandProcessor, "processor");
        this.commandReplies = Objects.requireNonNull(commandReplyProcessor, "commandReplies");
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.accounts = Objects.requireNonNull(accountAccess, "accounts");
        this.mapper = Objects.requireNonNull(objectMapper, "mapper");
    }

    /**
     * Creates a direct-purchase hold. An order type that is missing, unknown (null here)
     * or not DIRECT_PURCHASE is rejected as INVALID_ORDER_TYPE inside the flow.
     * @param context envelope data of the command
     * @param command hold creation command
     * @return created hold and whether it was a replay
     * @throws HoldSyncRejectionException for a business rejection or a reused request_id
     */
    public CoinHoldSyncResult<CoinHoldCreateResponse> create(HoldCommandContext context,
                                                             HoldCommand.Create command) {
        return finish(context, commandReplies.processSync(HoldCommandProcessor.inbound(context),
                new SyncReplyingCommand<>() {
                    @Override
                    public SyncReply<CoinHoldCreateResponse> apply() {
                        if (command.orderType() != HoldOrderType.DIRECT_PURCHASE) {
                            throw HoldCommandProcessor.asRejection(new InvalidHoldOrderTypeException(
                                    "Only DIRECT_PURCHASE is accepted over HTTP"));
                        }
                        HoldCommandProcessor.AttemptResult attempt = processor.attempt(context, command);
                        return new SyncReply<>(toCreateResponse(attempt.hold()), attempt.message());
                    }

                    @Override
                    public OutboxMessage rejectionReply(CommandRejectedException rejection) {
                        return processor.rejectionReply(context, command, rejection);
                    }

                    @Override
                    public CoinHoldCreateResponse deserializeSuccess(StoredCommandReply reply) {
                        HoldCreatedPayload payload = read(reply, HoldCreatedPayload.class);
                        return new CoinHoldCreateResponse(payload.holdId(), payload.orderId(),
                                payload.orderType(), payload.status(), payload.amount(), payload.expiresAt(),
                                payload.studentId(), payload.courseId());
                    }

                    @Override
                    public boolean isCompatibleReply(StoredCommandReply reply) {
                        return isSameCreate(reply, command);
                    }
                }));
    }

    /**
     * Confirms a direct-purchase hold. A hold of another organization is read as a
     * missing one (HOLD_NOT_FOUND), before its order type is looked at.
     * @param context envelope data of the command
     * @param command hold confirm command
     * @return confirmed hold and whether it was a replay
     * @throws HoldSyncRejectionException for a business rejection or a reused request_id
     */
    public CoinHoldSyncResult<CoinHoldConfirmResponse> confirm(HoldCommandContext context,
                                                               HoldCommand.Confirm command) {
        return finish(context, commandReplies.processSync(HoldCommandProcessor.inbound(context),
                new SyncReplyingCommand<>() {
                    @Override
                    public SyncReply<CoinHoldConfirmResponse> apply() {
                        requireVisibleDirectPurchase(command.holdId());
                        HoldCommandProcessor.AttemptResult attempt = processor.attempt(context, command);
                        return new SyncReply<>(toConfirmResponse(attempt.hold()), attempt.message());
                    }

                    @Override
                    public OutboxMessage rejectionReply(CommandRejectedException rejection) {
                        return processor.rejectionReply(context, command, rejection);
                    }

                    @Override
                    public CoinHoldConfirmResponse deserializeSuccess(StoredCommandReply reply) {
                        HoldConfirmedPayload payload = read(reply, HoldConfirmedPayload.class);
                        return new CoinHoldConfirmResponse(payload.holdId(), payload.orderId(),
                                payload.orderType(), HoldStatus.COMMITTED, payload.amount(),
                                payload.studentId(), payload.courseId());
                    }

                    @Override
                    public boolean isCompatibleReply(StoredCommandReply reply) {
                        return isSameConfirm(reply, command);
                    }
                }));
    }

    private <T> CoinHoldSyncResult<T> finish(HoldCommandContext context, SyncResult<T> result) {
        if (result.isConflict()) {
            processor.auditConflict(context);
            throw new HoldSyncRejectionException(ApiErrorCode.REQUEST_ID_CONFLICT,
                    "The request_id " + context.eventId() + " was already used for a different request");
        }
        processor.auditRedelivery(context, result.outcome());
        if (result.isRejection()) {
            HoldRejectedPayload payload = read(result.storedReply(), HoldRejectedPayload.class);
            throw new HoldSyncRejectionException(toApiErrorCode(payload.reason()), payload.message());
        }
        return new CoinHoldSyncResult<>(result.result(), result.isRedelivery());
    }

    // Same rule as GET /holds/{holdId}: the account lookup only sees the caller's organization.
    private void requireVisibleDirectPurchase(UUID holdId) {
        CoinHoldEntity hold = holds.findById(holdId)
                .filter(found -> accounts.findOptionalByKey(new AccountKey(found.getStudentId(), found.getCourseId()))
                        .filter(account -> found.getAccountId().equals(account.getAccountId()))
                        .isPresent())
                .orElseThrow(() -> HoldCommandProcessor.asRejection(new HoldNotFoundException(holdId)));
        if (hold.getOrderType() != HoldOrderType.DIRECT_PURCHASE) {
            throw HoldCommandProcessor.asRejection(new InvalidHoldOrderTypeException(holdId, hold.getOrderType()));
        }
    }

    // A replay must be the same request, as in the chest endpoint: other student, course,
    // order or amount is a 409. shortcut: a saved rejection keeps no amount, so only the
    // order and the account are compared for it.
    private boolean isSameCreate(StoredCommandReply reply, HoldCommand.Create command) {
        String partitionKey = command.studentId() + PARTITION_SEPARATOR + command.courseId();
        if (!partitionKey.equals(reply.partitionKey())) {
            return false;
        }
        if (CoinHoldEventType.HOLD_CREATED.name().equals(reply.eventType())) {
            HoldCreatedPayload payload = read(reply, HoldCreatedPayload.class);
            return command.orderId().equals(payload.orderId()) && command.amount() != null
                    && command.amount().compareTo(payload.amount()) == 0;
        }
        return CoinHoldEventType.HOLD_REJECTED.name().equals(reply.eventType())
                && command.orderId().equals(reply.aggregateId())
                && read(reply, HoldRejectedPayload.class).holdId() == null;
    }

    private static boolean isSameConfirm(StoredCommandReply reply, HoldCommand.Confirm command) {
        boolean confirmReply = CoinHoldEventType.HOLD_CONFIRMED.name().equals(reply.eventType())
                || CoinHoldEventType.HOLD_REJECTED.name().equals(reply.eventType());
        return confirmReply && command.holdId().toString().equals(reply.aggregateId());
    }

    private static CoinHoldCreateResponse toCreateResponse(CoinHoldEntity hold) {
        return new CoinHoldCreateResponse(hold.getId(), hold.getOrderId(), hold.getOrderType(), hold.getStatus(),
                hold.getAmount(), hold.getExpiresAt(), hold.getStudentId(), hold.getCourseId());
    }

    private static CoinHoldConfirmResponse toConfirmResponse(CoinHoldEntity hold) {
        return new CoinHoldConfirmResponse(hold.getId(), hold.getOrderId(), hold.getOrderType(), hold.getStatus(),
                hold.getAmount(), hold.getStudentId(), hold.getCourseId());
    }

    private <T> T read(StoredCommandReply reply, Class<T> type) {
        try {
            return mapper.readValue(reply.payload(), type);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Failed to read the saved " + type.getSimpleName(), failure);
        }
    }

    private static ApiErrorCode toApiErrorCode(HoldRejectionReason reason) {
        if (reason == null) {
            return ApiErrorCode.INTERNAL_ERROR;
        }
        return switch (reason) {
            case INSUFFICIENT_BALANCE -> ApiErrorCode.INSUFFICIENT_BALANCE;
            case HOLD_ALREADY_EXISTS -> ApiErrorCode.HOLD_ALREADY_EXISTS;
            case INVALID_HOLD_STATE -> ApiErrorCode.INVALID_HOLD_STATE;
            case ACCOUNT_INACTIVE -> ApiErrorCode.ACCOUNT_INACTIVE;
            case HOLD_NOT_FOUND -> ApiErrorCode.HOLD_NOT_FOUND;
            case ACCOUNT_NOT_FOUND -> ApiErrorCode.ACCOUNT_NOT_FOUND;
            case INVALID_AMOUNT -> ApiErrorCode.INVALID_AMOUNT;
            case INVALID_ORDER_TYPE -> ApiErrorCode.INVALID_ORDER_TYPE;
            case INVALID_TTL -> ApiErrorCode.INVALID_TTL;
            case MALFORMED_COMMAND -> ApiErrorCode.MALFORMED_COMMAND;
            default -> ApiErrorCode.INTERNAL_ERROR;
        };
    }
}
