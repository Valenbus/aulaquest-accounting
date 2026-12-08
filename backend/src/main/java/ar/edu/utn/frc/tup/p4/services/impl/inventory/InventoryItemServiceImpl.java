package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquippedItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConsumedReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import ar.edu.utn.frc.tup.p4.entity.inventory.ConsumptionRule;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.RevokedOrderRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditResult;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Creates item instances for confirmed purchases. All writes happen inside the
 * caller transaction: the repository and the outbox are written together and
 * roll back together. Joins never opens an independent commit.
 */
@Service
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true", matchIfMissing = false)
public class InventoryItemServiceImpl implements InventoryItemService {

    /** item_effect of shields: what Motor looks at, not the item_type. */
    private static final String SHIELD_ITEM_EFFECT = "ABSORB_FAILURE";

    /** Inventory repository; enforces the writable transaction boundary. */
    private final InventoryItemRepository itemRepository;
    /** Account identity mirror of person 1. */
    private final InventoryAccountPort accountPort;
    /** Outbox mirror of person 8; written in the same transaction. */
    private final OutboxEventPort outboxPort;
    /** JSON serializer for the accounting event payload. */
    private final ObjectMapper objectMapper;
    /** Counters of credited items and spent charges. */
    private final InventoryMetrics metrics;

    /** Audit lines of the credit and of the charges spent by a settled attempt. */
    private final AuditLogger auditLogger;
    /** Orders whose revocation arrived before their item. */
    private final RevokedOrderRepository revokedOrders;
    /** Registry of the transitions that a challenge causes on an item. */
    private final InventoryItemTransitionService transitions;
    /** Time source: the validity of a time based item is judged against it. */
    private final Clock clock;

    /** {@inheritDoc} */
    @Override
    public ItemCreditResult creditItem(String eventId, ItemConfirmed confirmed) {
        return new InventoryItemCrediting(itemRepository, accountPort, outboxPort, objectMapper,
                metrics, revokedOrders, transitions).creditItem(eventId, confirmed);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<ReservedItem> reserveItemsForChallenge(UUID accountId, String challengeId,
                                                        List<UUID> itemInstanceIds) {
        return new InventoryReservationWrites(itemRepository, transitions)
                .reserveItems(accountId, challengeId, itemInstanceIds);
    }

    /** {@inheritDoc} */
    @Override
    public List<ReservedItem> reserveApplicableItemsForChallenge(UUID accountId, String challengeId,
            String contentType, ItemSelectionFilter filter, boolean isExam) {
        List<ReservedItem> alreadyReserved = findReservedItemsForChallenge(accountId, challengeId);
        if (!alreadyReserved.isEmpty()) {
            return alreadyReserved;
        }
        if (filter.allowsNothing()) {
            return List.of();
        }
        List<UUID> selected = ChallengeItemSelector.select(findEquippedItems(accountId), contentType, filter, isExam);
        return reserveItemsForChallenge(accountId, challengeId, selected);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<EquippedItem> findEquippedItems(UUID accountId) {
        requireAccountId(accountId);
        // A time based item (tpi-accounting#447) enters a reservation, a preview
        // or a pinned selection only while it is valid: one that has ended and
        // is still EQUIPPED (the expiry job ends it later) does not.
        Instant now = clock.instant();
        return itemRepository.findByAccountIdAndStatusIn(accountId, Set.of(ItemStatus.EQUIPPED)).stream()
                .filter(item -> !item.isExpiredAt(now))
                .map(EquippedItem::of)
                .toList();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<ReservedItem> findReservedItemsForChallenge(UUID accountId, String challengeId) {
        requireAccountId(accountId);
        return itemRepository.findByAccountIdAndReservedChallengeIdAndStatus(accountId, challengeId,
                        ItemStatus.RESERVED).stream()
                .map(item -> new ReservedItem(item.getId(), item.getItemEffect(), item.getMultiplier()))
                .toList();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void resolveReservedItemsForChallenge(UUID accountId, String challengeId, List<UUID> consumedItemIds,
                                                 String eventId, String producer) {
        requireAccountId(accountId);
        Set<UUID> consumed = consumedItemIds == null ? Set.of() : Set.copyOf(consumedItemIds);
        List<InventoryItemEntity> reservedItems = itemRepository
                .lockByAccountIdAndReservedChallengeIdAndStatus(accountId, challengeId, ItemStatus.RESERVED);
        Set<UUID> reservedIds = reservedItems.stream().map(InventoryItemEntity::getId).collect(Collectors.toSet());
        InventoryAuditEvents.recordNotReserved(auditLogger, AuditActor.service(producer), eventId, accountId,
                challengeId, consumed, reservedIds);
        // A broken row of ours, not a Motor or student error. Every reserved item is
        // checked, listed or not: the settler takes shields off the list in most paths.
        for (InventoryItemEntity item : reservedItems) {
            if (!item.isTimeBased() && item.getRemainingUses() <= 0) {
                log.error("CRITICAL: reserved item {} of account {} has {} of {} uses left; attempt {}",
                        item.getId(), accountId, item.getRemainingUses(), item.getMaxCharges(), challengeId);
            }
        }
        List<InventoryItemEntity> consumedNow = new ArrayList<>();
        Instant now = clock.instant();
        for (InventoryItemEntity item : reservedItems) {
            // A time based item never spends a charge, nor reads consumption_rule
            // (null there): it ends or goes back to its row (D5, #447).
            boolean spent = !item.isTimeBased() && consumed.contains(item.getId());
            if (item.resolve(challengeId, spent, now)) {
                consumedNow.add(item);
            }
            transitions.recordResolved(item, challengeId, spent);
            if (spent) {
                // record: the line goes out with the commit of the attempt.
                auditLogger.record(InventoryAuditEvents.consumed(producer, eventId, challengeId, item));
            }
        }
        metrics.chargesSpent(reservedItems.stream().filter(item -> !item.isTimeBased()).toList(), consumed);
        if (!consumedNow.isEmpty()) {
            InventoryAccountHandle account = accountPort.findByAccountId(accountId)
                    .orElseThrow(() -> new AccountNotFoundException(accountId));
            for (InventoryItemEntity item : consumedNow) {
                publishConsumedEvent(item, account, challengeId);
            }
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<UUID> releaseReservedItemsForChallenge(UUID accountId, String challengeId) {
        return new InventoryReservationWrites(itemRepository, transitions)
                .releaseReservedItemsForChallenge(accountId, challengeId);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean anyIsShield(UUID accountId, String challengeId, List<UUID> itemInstanceIds) {
        requireAccountId(accountId);
        Set<UUID> ids = itemInstanceIds == null ? Set.of() : Set.copyOf(itemInstanceIds);
        return !ids.isEmpty() && itemRepository
                .findByAccountIdAndReservedChallengeIdAndStatus(accountId, challengeId, ItemStatus.RESERVED).stream()
                .filter(item -> ids.contains(item.getId()))
                .anyMatch(item -> SHIELD_ITEM_EFFECT.equals(item.getItemEffect()));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<UUID> findReservedShields(UUID accountId, String challengeId, List<UUID> itemInstanceIds) {
        requireAccountId(accountId);
        Set<UUID> ids = itemInstanceIds == null ? Set.of() : Set.copyOf(itemInstanceIds);
        if (ids.isEmpty()) {
            return List.of();
        }
        return itemRepository
                .findByAccountIdAndReservedChallengeIdAndStatus(accountId, challengeId, ItemStatus.RESERVED).stream()
                .filter(item -> ids.contains(item.getId()))
                .filter(item -> SHIELD_ITEM_EFFECT.equals(item.getItemEffect()))
                .map(InventoryItemEntity::getId)
                .toList();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<UUID> findReservedPassOnlyItems(UUID accountId, String challengeId, List<UUID> itemInstanceIds) {
        requireAccountId(accountId);
        Set<UUID> ids = itemInstanceIds == null ? Set.of() : Set.copyOf(itemInstanceIds);
        if (ids.isEmpty()) {
            return List.of();
        }
        return itemRepository
                .findByAccountIdAndReservedChallengeIdAndStatus(accountId, challengeId, ItemStatus.RESERVED).stream()
                .filter(item -> ids.contains(item.getId()))
                .filter(item -> !SHIELD_ITEM_EFFECT.equals(item.getItemEffect()))
                .filter(item -> ConsumptionRule.orDefault(item.getConsumptionRule())
                        == ConsumptionRule.CONSUME_ON_PASS_ONLY)
                .map(InventoryItemEntity::getId)
                .toList();
    }

    private static void requireAccountId(UUID accountId) {
        if (accountId == null) {
            throw new IllegalArgumentException("accountId is required");
        }
    }

    private void publishConsumedEvent(InventoryItemEntity item, InventoryAccountHandle account, String challengeId) {
        ItemConsumedReason reason = item.isTimeBased()
                ? ItemConsumedReason.EXPIRED : ItemConsumedReason.CHARGES_EXHAUSTED;
        outboxPort.append(InventoryConsumedEvents.message(objectMapper, item, account.getStudentId(),
                account.getCourseCohortId(), challengeId, reason));
    }
}
