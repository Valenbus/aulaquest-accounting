package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.AuctionSettlement;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCommandType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmRequest;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateRequest;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldSyncResult;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldPurchaseReference;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldSyncRejectionException;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldSyncService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.UUID;

/**
 * Synchronous coin-hold facade implementing {@link CoinHoldSyncService}: maps the HTTP
 * request to a hold command and hands it to {@link HoldCommandSyncProcessor}, which owns
 * the business rules. Not @Transactional: the processor opens its own transactions.
 *
 * <p>The processor is defined with the Kafka hold commands (app.holds.commands.enabled), so
 * turning on app.holds.http.enabled without them stops the startup with a message naming both
 * flags, instead of a missing-bean error that does not say why.</p>
 */
@Service
@SuppressWarnings("PMD.CommentSize") // documents the HTTP contract
@ConditionalOnProperty(name = "app.holds.http.enabled", havingValue = "true")
public final class CoinHoldSyncServiceImpl implements CoinHoldSyncService {

    /** Synchronous path of the hold commands. */
    private final HoldCommandSyncProcessor syncProcessor;

    /**
     * Wires the synchronous processor, which only exists with the hold commands on.
     * @param processorProvider provider of the synchronous processor
     * @throws IllegalStateException when app.holds.commands.enabled is off
     */
    @Autowired
    public CoinHoldSyncServiceImpl(ObjectProvider<HoldCommandSyncProcessor> processorProvider) {
        this(requireProcessor(processorProvider));
    }

    /**
     * Uses the given processor.
     * @param processor synchronous path of the hold commands
     */
    public CoinHoldSyncServiceImpl(HoldCommandSyncProcessor processor) {
        this.syncProcessor = Objects.requireNonNull(processor, "processor");
    }

    private static HoldCommandSyncProcessor requireProcessor(ObjectProvider<HoldCommandSyncProcessor> provider) {
        HoldCommandSyncProcessor processor = provider.getIfAvailable();
        if (processor == null) {
            throw new IllegalStateException("app.holds.http.enabled=true requires app.holds.commands.enabled=true");
        }
        return processor;
    }

    @Override
    public CoinHoldSyncResult<CoinHoldCreateResponse> createHold(
            String courseId, CoinHoldCreateRequest request, String producer) {
        Objects.requireNonNull(courseId, "courseId");
        Objects.requireNonNull(request, "request");
        HoldCommand.Create createCommand = new HoldCommand.Create(
                request.studentId(),
                courseId,
                request.orderId().toString(),
                parseOrderType(request.orderType()),
                request.amount(),
                null,
                new HoldPurchaseReference(request.offerId(), request.creditsQuantity()));
        return syncProcessor.create(context(request.requestId(), CoinHoldCommandType.HOLD_CREATE_REQUESTED,
                producer), createCommand);
    }

    @Override
    public CoinHoldSyncResult<CoinHoldConfirmResponse> confirmHold(
            UUID holdId, CoinHoldConfirmRequest request, String producer) {
        Objects.requireNonNull(holdId, "holdId");
        Objects.requireNonNull(request, "request");
        HoldCommand.Confirm confirmCommand = new HoldCommand.Confirm(holdId, parseSettlement(request.settlement()));
        return syncProcessor.confirm(context(request.requestId(), CoinHoldCommandType.HOLD_CONFIRM_REQUESTED,
                producer), confirmCommand);
    }

    private static HoldCommandContext context(UUID requestId, CoinHoldCommandType type, String producer) {
        return new HoldCommandContext(requestId.toString(), type, Objects.requireNonNull(producer, "producer"),
                HoldCommandContext.Transport.HTTP);
    }

    // An unknown order type stays null: the processor rejects it as INVALID_ORDER_TYPE,
    // recorded under the request_id like any other rejection.
    private static HoldOrderType parseOrderType(String orderType) {
        try {
            return HoldOrderType.valueOf(orderType.trim());
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    private static AuctionSettlement parseSettlement(String settlement) {
        if (settlement == null || settlement.isBlank()) {
            return null;
        }
        try {
            return AuctionSettlement.valueOf(settlement.trim());
        } catch (IllegalArgumentException e) {
            throw new HoldSyncRejectionException(ApiErrorCode.MALFORMED_COMMAND,
                    "Unknown settlement: " + settlement, e);
        }
    }
}
