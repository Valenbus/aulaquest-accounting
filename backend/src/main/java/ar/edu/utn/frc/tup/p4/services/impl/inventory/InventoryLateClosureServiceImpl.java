package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConsumedReason;
import ar.edu.utn.frc.tup.p4.entity.inventory.ConsumptionRule;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryLateClosureService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Resolves the items of a late closure (#588) from the registry of transitions: the
 * items the attempt released and has not resolved yet. Each item is locked before it
 * changes, in the order of its id, and its movement is recorded as RESOLVED.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true", matchIfMissing = false)
@Transactional(propagation = Propagation.MANDATORY)
@SuppressWarnings("PMD.CommentSize") // one @param per collaborator
public class InventoryLateClosureServiceImpl implements InventoryLateClosureService {

    /** A listed item that the late closure could not spend: it keeps its charges. */
    static final String NOT_SPENT_ACTION = "LATE_CLOSURE_ITEM_NOT_SPENT";

    /** item_effect of shields: what Motor looks at, not the item_type. */
    private static final String SHIELD_ITEM_EFFECT = "ABSORB_FAILURE";

    /** Registry of the transitions that a challenge causes on an item. */
    private final InventoryItemTransitionRepository transitionRepository;
    /** Items, read with a lock before they change. */
    private final InventoryItemRepository itemRepository;
    /** Records the movement of each item. */
    private final InventoryItemTransitionService transitions;
    /** Student and cohort of the account, for ITEM_CONSUMED. */
    private final InventoryAccountPort accountPort;
    /** Outbox, written in the same transaction. */
    private final OutboxEventPort outboxPort;
    /** Serializer of the ITEM_CONSUMED payload. */
    private final ObjectMapper objectMapper;
    /** Counters of spent charges. */
    private final InventoryMetrics metrics;
    /** Audit lines of the spent and the kept charges. */
    private final AuditLogger auditLogger;

    /** {@inheritDoc} */
    @Override
    public List<UUID> findReleasedShields(UUID accountId, String challengeId, List<UUID> listed) {
        return releasedListed(accountId, challengeId, listed, InventoryLateClosureServiceImpl::isShield);
    }

    /** {@inheritDoc} */
    @Override
    public List<UUID> findReleasedPassOnlyItems(UUID accountId, String challengeId, List<UUID> listed) {
        return releasedListed(accountId, challengeId, listed, item -> !isShield(item)
                && ConsumptionRule.orDefault(item.getConsumptionRule()) == ConsumptionRule.CONSUME_ON_PASS_ONLY);
    }

    /** {@inheritDoc} */
    @Override
    public Set<UUID> resolveReleasedItems(UUID accountId, String challengeId, List<UUID> spend, String eventId,
                                          String producer) {
        Set<UUID> toSpend = spend == null ? Set.of() : Set.copyOf(spend);
        List<InventoryItemEntity> resolved = new ArrayList<>();
        Set<UUID> spent = new HashSet<>();
        for (UUID itemId : transitionRepository.findReleasedUnresolvedItemIds(accountId, challengeId)) {
            InventoryItemEntity item = lockItem(itemId);
            Resolution resolution = resolveOne(item, toSpend, challengeId, eventId, producer);
            if (resolution != Resolution.NO_ROW) {
                resolved.add(item);
            }
            if (resolution == Resolution.SPENT) {
                spent.add(itemId);
            }
        }
        metrics.chargesSpent(resolved, spent);
        publishConsumed(accountId, challengeId, resolved.stream()
                .filter(item -> spent.contains(item.getId()) && item.getStatus() == ItemStatus.CONSUMED)
                .toList());
        return spent;
    }

    /** What the late closure did to one released item. */
    private enum Resolution {
        /** No RESOLVED row: terminal, or reserved by another attempt and not spent. */
        NO_ROW,
        /** RESOLVED row, no charge spent. */
        KEPT,
        /** RESOLVED row with one charge spent. */
        SPENT
    }

    private Resolution resolveOne(InventoryItemEntity item, Set<UUID> toSpend, String challengeId, String eventId,
                                  String producer) {
        ItemStatus before = item.getStatus();
        if (before == ItemStatus.REVOKED || before == ItemStatus.CONSUMED) {
            // Terminal: the CHECK has no move out of it.
            auditNotSpent(toSpend, item, challengeId, eventId, producer);
            return Resolution.NO_ROW;
        }
        boolean spendIt = toSpend.contains(item.getId()) && !item.isTimeBased();
        if (spendIt && !item.canSpendChargeOutsideReservation(challengeId)) {
            auditNotSpent(toSpend, item, challengeId, eventId, producer);
            spendIt = false;
        }
        if (!spendIt && before == ItemStatus.RESERVED) {
            // Reserved by another attempt and not spent: it belongs to that
            // reservation, and RESERVED to RESERVED needs a spent charge.
            return Resolution.NO_ROW;
        }
        if (spendIt) {
            item.spendChargeForLateClosure(challengeId);
            auditLogger.record(InventoryAuditEvents.consumed(producer, eventId, challengeId, item));
        }
        transitions.recordLateResolved(item, challengeId, before, spendIt);
        return spendIt ? Resolution.SPENT : Resolution.KEPT;
    }

    // The registry names it, so a missing item is a broken row of ours.
    private InventoryItemEntity lockItem(UUID itemId) {
        Optional<InventoryItemEntity> item = itemRepository.lockById(itemId);
        if (item.isEmpty()) {
            throw new IllegalStateException("Item " + itemId + " of the registry is missing");
        }
        return item.get();
    }

    private List<UUID> releasedListed(UUID accountId, String challengeId, List<UUID> listed,
                                      Predicate<InventoryItemEntity> rule) {
        if (listed == null || listed.isEmpty()) {
            return List.of();
        }
        Set<UUID> ids = Set.copyOf(listed);
        return transitionRepository.findReleasedUnresolvedItemIds(accountId, challengeId).stream()
                .filter(ids::contains)
                .map(itemRepository::findById)
                .flatMap(Optional::stream)
                .filter(rule)
                .map(InventoryItemEntity::getId)
                .toList();
    }

    private static boolean isShield(InventoryItemEntity item) {
        return SHIELD_ITEM_EFFECT.equals(item.getItemEffect());
    }

    // Only for an item Motor listed: one it did not list was not meant to be spent.
    private void auditNotSpent(Set<UUID> toSpend, InventoryItemEntity item, String challengeId, String eventId,
                               String producer) {
        if (!toSpend.contains(item.getId())) {
            return;
        }
        log.info("Late closure of attempt {} could not spend item {}: status {}, {} charges left", challengeId,
                item.getId(), item.getStatus(), item.getRemainingUses());
        auditLogger.record(AuditEvent.of(NOT_SPENT_ACTION, AuditActor.service(producer), AuditResult.SUCCESS)
                .accountId(item.getAccountId())
                .reference(challengeId)
                .detail("eventId", eventId)
                .detail("itemInstanceId", item.getId())
                .detail("status", item.getStatus())
                .detail("remainingUses", Objects.requireNonNullElse(item.getRemainingUses(), 0))
                .build());
    }

    private void publishConsumed(UUID accountId, String challengeId, List<InventoryItemEntity> consumedNow) {
        if (consumedNow.isEmpty()) {
            return;
        }
        InventoryAccountHandle account = accountPort.findByAccountId(accountId)
                .orElseThrow(() -> new AccountNotFoundException(accountId));
        for (InventoryItemEntity item : consumedNow) {
            outboxPort.append(InventoryConsumedEvents.message(objectMapper, item, account.getStudentId(),
                    account.getCourseCohortId(), challengeId, ItemConsumedReason.CHARGES_EXHAUSTED));
        }
    }
}
