package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryEventType;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeFailedPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeFailureReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokedPayload;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.RevokedOrderRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemRevocationService;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;

/**
 * {@inheritDoc}
 * <p>The account is locked before the item, as every inventory write does. The answer is
 * built here and written by the command reply processor, so a redelivered command gets the
 * same answer back instead of running this again.
 */
@SuppressWarnings("PMD.CommentSize")
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true", matchIfMissing = false)
public class ItemRevocationServiceImpl implements ItemRevocationService {

    /** The outbox only knows the aggregates of the module; the order is routed like an item. */
    private static final String AGGREGATE_TYPE = "INVENTORY_ITEM";
    /** Same separator as the partition key of every inventory event. */
    private static final String PARTITION_SEPARATOR = ":";
    /** Longest reason that revoked_orders.revoke_reason stores. */
    private static final int REASON_MAX_LENGTH = 64;
    /** Short explanations Market can log; they carry no internal detail. */
    private static final Map<ItemRevokeFailureReason, String> MESSAGES = Map.of(
            ItemRevokeFailureReason.ITEM_ALREADY_CONSUMED, "The item was already used up in a challenge",
            ItemRevokeFailureReason.ITEM_RESERVED, "The item is reserved by a challenge in progress");

    /** Account identity and locking mirror of person 1. */
    private final InventoryAccountPort accountPort;
    /** Inventory repository; enforces the writable transaction boundary. */
    private final InventoryItemRepository itemRepository;
    /** Orders revoked before their item arrived. */
    private final RevokedOrderRepository revokedOrders;
    /** Common mapper: it writes the payload in snake_case. */
    private final ObjectMapper objectMapper;
    /** Audit line of the revocation. */
    private final AuditLogger auditLogger;
    /** Counts how each request ended. */
    private final InventoryMetrics metrics;
    /** Item ledger: records the revocation. */
    private final InventoryItemTransitionService transitions;

    /**
     * {@inheritDoc}
     */
    @Override
    public OutboxMessage revoke(String eventId, String producer, ItemRevokeRequested request) {
        Optional<InventoryAccountHandle> known = accountPort.findOptionalByKey(request.studentId(),
                request.courseCohortId());
        if (known.isEmpty()) {
            metrics.revocationEnded(InventoryMetrics.RevocationResult.NOTHING);
            return revoked(eventId, request, 0);
        }
        InventoryAccountHandle account = accountPort.lockByKey(request.studentId(), request.courseCohortId());
        Optional<InventoryItemEntity> found = itemRepository.lockByAccountIdAndOrderId(account.getAccountId(),
                request.orderId());
        if (found.isEmpty()) {
            revokedOrders.registerIfAbsent(account.getAccountId(), request.orderId(),
                    truncate(request.revokeReason()), eventId);
            auditLogger.record(InventoryAuditEvents.revoked(producer, eventId, account.getAccountId(), request,
                    null, 0));
            metrics.revocationEnded(InventoryMetrics.RevocationResult.NOTHING);
            return revoked(eventId, request, 0);
        }
        InventoryItemEntity item = found.get();
        return switch (item.getStatus()) {
            case AVAILABLE, EQUIPPED -> {
                ItemStatus before = item.getStatus();
                item.revoke();
                transitions.recordRevoked(item, before);
                auditLogger.record(InventoryAuditEvents.revoked(producer, eventId, account.getAccountId(),
                        request, item, 1));
                metrics.revocationEnded(InventoryMetrics.RevocationResult.REVOKED);
                yield revoked(eventId, request, 1);
            }
            case RESERVED -> failed(producer, eventId, account, request, item,
                    ItemRevokeFailureReason.ITEM_RESERVED, InventoryMetrics.RevocationResult.RESERVED);
            case CONSUMED -> failed(producer, eventId, account, request, item,
                    ItemRevokeFailureReason.ITEM_ALREADY_CONSUMED, InventoryMetrics.RevocationResult.CONSUMED);
            // REVOKED: a second request for the same order takes nothing back.
            case REVOKED -> {
                metrics.revocationEnded(InventoryMetrics.RevocationResult.NOTHING);
                yield revoked(eventId, request, 0);
            }
        };
    }

    private OutboxMessage failed(String producer, String eventId, InventoryAccountHandle account,
                                          ItemRevokeRequested request, InventoryItemEntity item,
                                          ItemRevokeFailureReason reason,
                                          InventoryMetrics.RevocationResult counted) {
        metrics.revocationEnded(counted);
        auditLogger.record(InventoryAuditEvents.revokeRejected(producer, eventId, account.getAccountId(), request,
                item, reason));
        return message(eventId, request, InventoryEventType.ITEM_REVOKE_FAILED, serialize(
                new ItemRevokeFailedPayload(correlation(eventId, request), request.orderId(), request.studentId(),
                        request.courseCohortId(), reason.name(), MESSAGES.get(reason))));
    }

    private OutboxMessage revoked(String eventId, ItemRevokeRequested request, int count) {
        return message(eventId, request, InventoryEventType.ITEM_REVOKED, serialize(
                new ItemRevokedPayload(correlation(eventId, request), request.orderId(), request.studentId(),
                        request.courseCohortId(), count)));
    }

    private static OutboxMessage message(String eventId, ItemRevokeRequested request,
                                                  InventoryEventType type, String payload) {
        return new OutboxMessage(InventoryEventIds.of(type.name(), eventId), AGGREGATE_TYPE,
                request.orderId(), request.studentId() + PARTITION_SEPARATOR + request.courseCohortId(),
                type.name(), payload);
    }

    private static String correlation(String eventId, ItemRevokeRequested request) {
        String correlationId = request.correlationId();
        return correlationId == null || correlationId.isBlank() ? eventId : correlationId;
    }

    private static String truncate(String reason) {
        return reason.length() <= REASON_MAX_LENGTH ? reason : reason.substring(0, REASON_MAX_LENGTH);
    }

    private String serialize(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize the answer of ITEM_REVOKE_REQUESTED", e);
        }
    }
}
