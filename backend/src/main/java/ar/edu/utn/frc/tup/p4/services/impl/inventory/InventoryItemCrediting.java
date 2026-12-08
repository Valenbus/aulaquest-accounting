package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryEventType;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditedPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemIcon;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.ConsumptionRule;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.OrderItemMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.OrderRevokedException;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.RevokedOrderRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAuditConstants;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditResult;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** Credits a purchased item within the transaction established by the caller. */
@Slf4j(topic = "ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemServiceImpl")
@RequiredArgsConstructor
final class InventoryItemCrediting {
    /** Inventory event aggregate type. */
    private static final String AGGREGATE_TYPE = "INVENTORY_ITEM";
    /** Separates the student and course in the partition key. */
    private static final String PARTITION_SEPARATOR = ":";
    /** Item persistence. */
    private final InventoryItemRepository itemRepository;
    /** Account lookup and locking. */
    private final InventoryAccountPort accountPort;
    /** Transactional outbox. */
    private final OutboxEventPort outboxPort;
    /** Event serializer. */
    private final ObjectMapper objectMapper;
    /** Credit metrics. */
    private final InventoryMetrics metrics;
    /** Previously revoked orders. */
    private final RevokedOrderRepository revokedOrders;
    /** Item transition history. */
    private final InventoryItemTransitionService transitions;

    ItemCreditResult creditItem(String eventId, ItemConfirmed confirmed) {
        // Locked, so two ITEM_CONFIRMED of one order cannot both pass the check below.
        InventoryAccountHandle account = accountPort.lockByKey(confirmed.studentId(),
                confirmed.courseCohortId());
        // The order goes before the account state, like a life purchase: an
        // order already credited gets its ITEM_CREDITED after the unenrollment
        // too (#521, INV-03).
        Optional<InventoryItemEntity> existing = itemRepository
                .lockByAccountIdAndOrderId(account.getAccountId(), confirmed.orderId());
        if (existing.isPresent()) {
            // A revoked item is not the item of a purchase that went through: answering
            // ITEM_CREDITED would tell Market the opposite of what the revocation did.
            if (existing.get().getStatus() == ItemStatus.REVOKED) {
                throw new OrderRevokedException(confirmed.orderId());
            }
            return repeatedOrder(eventId, existing.get(), confirmed, account);
        }
        // PENDIENTE DE CONFIRMAR: cuenta inactiva rechazada de forma provisional.
        account.requireActive();
        // Market took this order back. The account is locked, so a
        // revocation cannot commit between this read and the insert.
        if (revokedOrders.isRevoked(account.getAccountId(), confirmed.orderId())) {
            throw new OrderRevokedException(confirmed.orderId());
        }
        // The inbound handler already rejected a missing ceiling and an
        // unknown scope, and the
        // reporting handler a missing one (INVALID_ITEM).
        ApplicableChallengeScope scope = ApplicableChallengeScope.valueOf(confirmed.applicableChallengeScope());
        // The icon is cosmetic: a value that cannot be used is
        // dropped, never a reason not to credit the item.
        ItemIcon icon = ItemIcon.from(confirmed.itemType(), confirmed.iconShape(), confirmed.iconVariant());
        if (!icon.ignoredFields().isEmpty()) {
            log.warn("Ignored icon fields {} of event {} for order {}", icon.ignoredFields(), eventId,
                    confirmed.orderId());
        }
        // An unknown rule was already answered with INVALID_ITEM upstream. A time based
        // boost ignores it (Market sends none for it), so it is stored as null.
        ConsumptionRule rule = confirmed.timeBased() ? null : confirmed.knownConsumptionRule();
        ItemSnapshot snapshot = new ItemSnapshot(confirmed.catalogItemId(), confirmed.itemName(),
                confirmed.itemType(), confirmed.itemEffect(), scope, confirmed.orderId(), confirmed.maxCharges(),
                icon.shape(), icon.variant(), rule, confirmed.validMultiplier(),
                confirmed.validUsableInExams());
        // A duration without max_charges makes it a time based item.
        // Its expires_datetime is set when it is persisted.
        InventoryItemEntity item = confirmed.timeBased()
                ? InventoryItemEntity.createTimeBased(account.getAccountId(), InventoryAuditConstants.SYSTEM_USER,
                        snapshot, confirmed.validDurationMinutes())
                : InventoryItemEntity.create(account.getAccountId(), InventoryAuditConstants.SYSTEM_USER, snapshot);
        itemRepository.insert(item);
        transitions.recordAcquired(item);
        publishCreditedEvent(eventId, item, account);
        metrics.creditEnded(ItemCreditResult.Outcome.CREDITED);
        log.debug("Credited item {} for event {} student {}", item.getId(), eventId, confirmed.studentId());
        return new ItemCreditResult(item, ItemCreditResult.Outcome.CREDITED);
    }

    // The order already has its instance. Answering with the same ITEM_CREDITED lets
    // Mercado close a purchase whose first answer it lost; nothing new is created.
    // Another catalog item is answered with ITEM_CREDIT_FAILED (#521, INV-02): the
    // reporter counts it as rejected, so it is not counted here.
    private ItemCreditResult repeatedOrder(String eventId, InventoryItemEntity existing,
                                           ItemConfirmed confirmed, InventoryAccountHandle account) {
        if (!Objects.equals(existing.getCatalogItemId(), confirmed.catalogItemId())) {
            log.error("CRITICAL: order {} of account {} already credited item {}, and now arrives for {}",
                    confirmed.orderId(), account.getAccountId(), existing.getCatalogItemId(),
                    confirmed.catalogItemId());
            throw new OrderItemMismatchException(confirmed.orderId());
        }
        publishCreditedEvent(eventId, existing, account);
        log.info("Order {} of account {} was already credited as item {}; event {} answered",
                confirmed.orderId(), account.getAccountId(), existing.getId(), eventId);
        metrics.creditEnded(ItemCreditResult.Outcome.DUPLICATE);
        return new ItemCreditResult(existing, ItemCreditResult.Outcome.DUPLICATE);
    }

    private void publishCreditedEvent(String confirmedEventId, InventoryItemEntity item,
                                      InventoryAccountHandle account) {
        ItemCreditedPayload payload = new ItemCreditedPayload(account.getStudentId(), account.getCourseCohortId(),
                item.getId(), item.getItemName(), item.getItemType(), item.getOrderId());
        String partitionKey = account.getStudentId() + PARTITION_SEPARATOR + account.getCourseCohortId();
        // From the ITEM_CONFIRMED answered; the instance id is new per attempt.
        String eventId = InventoryEventIds.of(InventoryEventType.ITEM_CREDITED.name(), confirmedEventId);
        outboxPort.append(new OutboxMessage(eventId, AGGREGATE_TYPE,
                item.getId().toString(), partitionKey, InventoryEventType.ITEM_CREDITED.name(), serialize(payload)));
    }

    private String serialize(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize inventory event", e);
        }
    }
}
