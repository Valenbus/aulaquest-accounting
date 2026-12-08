package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryEventType;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipResultPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.RejectedItem;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryPurchasePort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryPurchasePort.PurchaseStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Equip and unequip transitions. The command path writes inside the caller
 * transaction and returns the result event in the EquipResult, which the
 * command handler writes to the outbox as the reply. The student's selection
 * opens its own transaction and builds no event: nobody asked for it over
 * the bus, and Roadmap stopped equipping on 2026-09-30.
 */
@SuppressWarnings("PMD.CommentSize")
@Service
@Slf4j
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true", matchIfMissing = false)
public class InventoryItemTransactionServiceImpl implements InventoryItemTransactionService {

    /** Routing key of inventory items, provisional until person 8 confirms. */
    private static final String AGGREGATE_TYPE = "INVENTORY_ITEM";
    /** Partition key separator shaped studentId:courseCohortId. */
    private static final String PARTITION_SEPARATOR = ":";

    /** Inventory repository; enforces the writable transaction boundary. */
    private final InventoryItemRepository itemRepository;
    /** Account identity and locking mirror of person 1. */
    private final InventoryAccountPort accountPort;
    /** JSON serializer for the accounting event payload. */
    private final ObjectMapper objectMapper;
    /** Counters of equipped and unequipped items. */
    private final InventoryMetrics metrics;
    /** Tells whether the purchase behind an item was paid: an unpaid item is not equipped. */
    private final InventoryPurchasePort purchasePort;

    /** Time source: a time based item that ended is not equipped. */
    private final Clock clock;

    /** Constructs the inventory writer.
     * @param repository item repository
     * @param accounts account port
     * @param mapper JSON mapper
     * @param inventoryMetrics inventory metrics
     * @param purchases purchase port
     * @param time time source for the validity of a time based item
     */
    public InventoryItemTransactionServiceImpl(InventoryItemRepository repository, InventoryAccountPort accounts,
            ObjectMapper mapper, InventoryMetrics inventoryMetrics, InventoryPurchasePort purchases,
            Clock time) {
        this.itemRepository = repository;
        this.accountPort = accounts;
        this.objectMapper = mapper;
        this.metrics = inventoryMetrics;
        this.purchasePort = purchases;
        this.clock = time;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public EquipResult equipItems(String eventId, ItemEquipRequested request) {
        return transition(eventId, request, true);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public EquipResult unequipItems(String eventId, ItemEquipRequested request) {
        return transition(eventId, request, false);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EquipSelectionResult replaceEquippedSelection(String studentId, String courseCohortId,
                                                         List<EquipSelectionItem> selection) {
        // READ COMMITTED por lo mismo que la reserva de desafio
        // (ChallengeReservationServiceImpl): lockByKey hace una lectura comun
        // antes del FOR UPDATE, y en REPEATABLE READ esa lectura fija la foto
        // mientras se espera el lock de la cuenta. Con la foto vieja, una
        // reserva que confirmo en el medio se veria todavia EQUIPPED y este
        // pedido la desequiparia, borrando una reserva ya confirmada.
        InventoryAccountHandle account = accountPort.lockByKey(studentId, courseCohortId);
        account.requireActive();
        // Todos los items de la cuenta, bloqueados en orden de clave primaria:
        // dos pedidos a la vez del mismo alumno toman los locks en ese orden.
        List<InventoryItemEntity> items = itemRepository.lockByAccountId(account.getAccountId());
        // Un id repetido cuenta una vez, con la fila de su primera aparicion.
        Map<UUID, EquipmentRow> selected = new LinkedHashMap<>();
        if (selection != null) {
            selection.forEach(entry -> selected.putIfAbsent(entry.itemInstanceId(), entry.row()));
        }
        Set<UUID> own = new HashSet<>();
        SelectionOutcome outcome = new SelectionOutcome(items, selected,
                item -> purchaseConfirmed(account.getAccountId(), item), clock.instant());
        for (InventoryItemEntity item : items) {
            own.add(item.getId());
            outcome.apply(item, selected.get(item.getId()));
        }
        for (UUID id : selected.keySet()) {
            if (!own.contains(id)) {
                outcome.reject(id, ItemRejectionReason.ITEM_NOT_OWNED_BY_STUDENT);
            }
        }
        // Un pedido equipa y desequipa a la vez, asi que cuenta en las dos acciones.
        // Lo que cuenta es lo que cambio de estado, no el conjunto en que quedo la
        // cuenta: un item ya equipado y vuelto a listar no es un cambio. Los rechazos
        // son siempre de algo que se quiso equipar.
        metrics.equipRequest(InventoryMetrics.Action.EQUIP, outcome.newlyEquippedCount(), outcome.rejectedCount());
        metrics.equipRequest(InventoryMetrics.Action.UNEQUIP, outcome.unequippedCount(), 0);
        log.debug("Equipment selection of account {}: {} equipped, {} unequipped, {} rejected",
                account.getAccountId(), outcome.equippedCount(), outcome.unequippedCount(), outcome.rejectedCount());
        return outcome.result(account.getAccountId());
    }

    private EquipResult transition(String eventId, ItemEquipRequested request, boolean equip) {
        InventoryAccountHandle account = accountPort.lockByKey(request.studentId(), request.courseCohortId());
        account.requireActive();
        List<UUID> ids = request.itemInstanceIds() == null ? List.of() : request.itemInstanceIds();
        List<UUID> equipped = new ArrayList<>();
        List<RejectedItem> rejected = new ArrayList<>();
        Set<EffectInRow> occupied = new HashSet<>();
        Instant now = clock.instant();
        if (equip) {
            itemRepository.findByAccountIdAndStatusIn(account.getAccountId(),
                            Set.of(ItemStatus.EQUIPPED, ItemStatus.RESERVED))
                    .forEach(item -> occupied.add(new EffectInRow(item.getItemEffect(), item.getEquippedRow())));
        }
        for (UUID id : ids.stream().distinct().toList()) {
            InventoryItemEntity item = itemRepository.lockById(id).orElse(null);
            Optional<EquipmentRow> row = item == null ? Optional.empty() : rowFor(request.row(), item);
            Optional<ItemRejectionReason> rejection = rejectionOf(account, item, row, equip);
            if (rejection.isPresent()) {
                rejected.add(new RejectedItem(id, rejection.get()));
                continue;
            }
            if (equip) {
                if (!occupied.add(new EffectInRow(item.getItemEffect(), row.get()))) {
                    rejected.add(new RejectedItem(id, ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW));
                    continue;
                }
                item.equip(row.get(), now);
            } else {
                item.unequip();
            }
            equipped.add(id);
        }
        OutboxMessage reply = resultEvent(eventId, account, equipped, rejected, equip);
        metrics.equipRequest(equip ? InventoryMetrics.Action.EQUIP : InventoryMetrics.Action.UNEQUIP,
                equipped.size(), rejected.size());
        log.debug("Equip result for event {}: {} equipped, {} rejected", eventId, equipped.size(), rejected.size());
        return new EquipResult(List.copyOf(equipped), List.copyOf(rejected), reply);
    }

    // Market credits the item before it asks to confirm the hold: until the hold of the
    // order is COMMITTED the item exists but was not paid, so it cannot be equipped (and so
    // it can never enter a challenge). An order without a hold is not expected, because
    // Market creates the hold before it confirms the item; it is rejected and logged.
    private boolean purchaseConfirmed(UUID accountId, InventoryItemEntity item) {
        PurchaseStatus status = purchasePort.statusOf(accountId, item.getOrderId());
        if (status == PurchaseStatus.UNKNOWN) {
            log.warn("Item {} of account {} has order {} without a coin hold: it cannot be equipped",
                    item.getId(), accountId, item.getOrderId());
        }
        return status == PurchaseStatus.CONFIRMED;
    }

    // Por que el comando no puede transicionar el item, en el orden de siempre: de quien es,
    // su estado y, solo al equipar, la fila y el pago. Vacio si se puede.
    private Optional<ItemRejectionReason> rejectionOf(InventoryAccountHandle account, InventoryItemEntity item,
                                                      Optional<EquipmentRow> row, boolean equip) {
        if (item == null || !account.getAccountId().equals(item.getAccountId())) {
            return Optional.of(rejectionFor(account, item));
        }
        if (!isValidState(item.getStatus(), equip)) {
            return Optional.of(ItemRejectionReason.ITEM_NOT_AVAILABLE);
        }
        if (!equip) {
            return Optional.empty();
        }
        if (row.isEmpty()) {
            return Optional.of(ItemRejectionReason.ROW_NOT_ALLOWED);
        }
        if (item.isExpiredAt(clock.instant())) {
            return Optional.of(ItemRejectionReason.ITEM_EXPIRED);
        }
        return purchaseConfirmed(account.getAccountId(), item)
                ? Optional.empty() : Optional.of(ItemRejectionReason.PURCHASE_NOT_CONFIRMED);
    }

    // La fila del comando, si la trae y admite el alcance del item. Sin fila, la de su
    // alcance: ALL va a ALL_CHALLENGES y cada uno de los otros a la suya.
    private static Optional<EquipmentRow> rowFor(EquipmentRow requested, InventoryItemEntity item) {
        if (requested != null) {
            return requested.admits(item.getApplicableChallengeScope()) ? Optional.of(requested) : Optional.empty();
        }
        return Optional.of(EquipmentRow.defaultRowFor(item.getApplicableChallengeScope()));
    }

    private static ItemRejectionReason rejectionFor(InventoryAccountHandle account, InventoryItemEntity item) {
        if (item != null && !account.getAccountId().equals(item.getAccountId())) {
            return ItemRejectionReason.ITEM_NOT_OWNED_BY_STUDENT;
        }
        return ItemRejectionReason.ITEM_NOT_AVAILABLE;
    }

    private static boolean isValidState(ItemStatus status, boolean equip) {
        return equip ? status == ItemStatus.AVAILABLE : status == ItemStatus.EQUIPPED;
    }

    private OutboxMessage resultEvent(String eventId, InventoryAccountHandle account, List<UUID> equipped,
                                               List<RejectedItem> rejected, boolean equip) {
        InventoryEventType eventType = equip ? InventoryEventType.ITEM_EQUIP_RESULT
                : InventoryEventType.ITEM_UNEQUIP_RESULT;
        ItemEquipResultPayload payload = new ItemEquipResultPayload(eventId, account.getStudentId(),
                account.getCourseCohortId(), List.copyOf(equipped), List.copyOf(rejected));
        String partitionKey = account.getStudentId() + PARTITION_SEPARATOR + account.getCourseCohortId();
        return new OutboxMessage(InventoryEventIds.of(eventType.name(), eventId), AGGREGATE_TYPE,
                account.getAccountId().toString(), partitionKey, eventType.name(), serialize(payload));
    }

    private String serialize(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize inventory event", e);
        }
    }
}
