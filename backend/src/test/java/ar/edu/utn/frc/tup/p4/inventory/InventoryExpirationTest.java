package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.configs.InventoryExpirationConfiguration;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryExpirationScheduler;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryExpirationServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryExpirationRun;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryExpirationService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.slf4j.event.Level;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The expiry of time based items (tpi-accounting#447, PR C): the service and the job, with doubles. */
class InventoryExpirationTest {

    private static final Instant NOW = Instant.parse("2026-11-06T12:00:00Z");
    private static final Instant PAST = Instant.parse("2026-11-06T11:00:00Z");
    private static final String STUDENT = "student-1";
    private static final String COHORT = "cohort-1";

    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final InventoryItemRepository items = mock(InventoryItemRepository.class);
    private final InventoryItemTransitionService transitions = mock(InventoryItemTransitionService.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper().findAndRegisterModules();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final InventoryMetrics metrics = new InventoryMetrics(registry);
    private final InventoryExpirationServiceImpl service = new InventoryExpirationServiceImpl(accounts, items,
            transitions, outbox, mapper, new AuditLogger(), clock);

    // ---------- expireItem ----------

    @Test
    @DisplayName("it locks the account first, then the item, and leaves the transition, the event and the line")
    void anEndedItemExpiresWithItsTransitionEventAndAuditLine() throws Exception {
        StudentAccount account = account(true);
        InventoryItemEntity item = known(account, PAST, EquipmentRow.PRACTICAL);
        List<OutboxMessage> sent = new ArrayList<>();
        doAnswer(call -> sent.add(call.getArgument(0))).when(outbox).append(any());

        boolean expired;
        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            expired = service.expireItem(item.getId());
            lines = audit.lines("ITEM_EXPIRED");
        }

        assertTrue(expired);
        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        InOrder order = inOrder(items, accounts, transitions);
        order.verify(items).findById(item.getId());
        order.verify(accounts).lockById(account.getAccountId());
        order.verify(items).lockById(item.getId());
        order.verify(transitions).recordExpired(item, ItemStatus.EQUIPPED);
        assertEquals(1, sent.size());
        OutboxMessage message = sent.get(0);
        assertEquals("ITEM_CONSUMED", message.getEventType());
        assertEquals(item.getId().toString(), message.getAggregateId());
        assertEquals(STUDENT + ":" + COHORT, message.getPartitionKey());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertEquals("EXPIRED", payload.get("reason").asText());
        assertTrue(payload.has("challenge_id") && payload.get("challenge_id").isNull(),
                "the field is required by the contract and travels as an explicit null");
        assertEquals(item.getId().toString(), payload.get("item_instance_id").asText());
        assertEquals(STUDENT, payload.get("student_id").asText());
        assertEquals(COHORT, payload.get("course_id").asText());
        assertEquals(1, lines.size());
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("SYSTEM", fields.get("actorType"));
        assertEquals(account.getAccountId().toString(), fields.get("accountId"));
        assertEquals(item.getId().toString(), fields.get("reference"));
        assertEquals("EXPIRED", fields.get("reason"));
        assertEquals("EQUIPPED", fields.get("statusBefore"));
    }

    @Test
    @DisplayName("an item that was AVAILABLE expires too")
    void anAvailableItemExpires() {
        StudentAccount account = account(true);
        InventoryItemEntity item = known(account, PAST, null);

        assertTrue(service.expireItem(item.getId()));

        verify(transitions).recordExpired(item, ItemStatus.AVAILABLE);
    }

    @Test
    @DisplayName("the event id depends on the item and the reason, so a retry keeps it and two items differ")
    void theEventIdIsStablePerItem() {
        StudentAccount account = account(true);
        InventoryItemEntity first = known(account, PAST, null);
        InventoryItemEntity second = known(account, PAST, null);
        List<OutboxMessage> sent = new ArrayList<>();
        doAnswer(call -> sent.add(call.getArgument(0))).when(outbox).append(any());

        service.expireItem(first.getId());
        service.expireItem(second.getId());
        InventoryItemEntity again = known(account, PAST, null, first.getId());
        service.expireItem(again.getId());

        assertNotEquals(sent.get(0).getEventId(), sent.get(1).getEventId());
        assertEquals(sent.get(0).getEventId(), sent.get(2).getEventId());
        assertTrue(UUID.fromString(sent.get(0).getEventId()) != null);
    }

    @Test
    @DisplayName("an inactive account does not stop it: the item expires and requireActive is never asked")
    void anInactiveAccountDoesNotStopTheExpiry() {
        StudentAccount account = account(false);
        InventoryItemEntity item = known(account, PAST, null);

        List<String> lines;
        boolean expired;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            expired = service.expireItem(item.getId());
            lines = audit.lines("ITEM_EXPIRED");
        }

        assertTrue(expired);
        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        verify(account, never()).requireActive();
        verify(transitions).recordExpired(item, ItemStatus.AVAILABLE);
        verify(outbox).append(any());
        assertEquals(1, lines.size(), "the line is the same as for an active account");
    }

    @Test
    @DisplayName("it opens the organization of the account while it writes, and closes it after")
    void theOrganizationOfTheAccountIsOpenWhileItWrites() {
        StudentAccount account = account(true);
        InventoryItemEntity item = known(account, PAST, null);
        List<Optional<String>> seen = new ArrayList<>();
        doAnswer(call -> seen.add(OrganizationContext.current())).when(outbox).append(any());

        service.expireItem(item.getId());

        assertEquals(List.of(Optional.of(account.getOrganizationId())), seen);
        assertTrue(OrganizationContext.current().isEmpty());
    }

    @Test
    @DisplayName("an item that another flow reserved before the lock is skipped without writing")
    void anItemReservedBeforeTheLockIsSkipped() {
        StudentAccount account = account(true);
        InventoryItemEntity item = known(account, PAST, EquipmentRow.PRACTICAL);
        item.reserve("attempt-1");

        assertFalse(service.expireItem(item.getId()));

        assertEquals(ItemStatus.RESERVED, item.getStatus());
        verify(transitions, never()).recordExpired(any(), any());
        verify(outbox, never()).append(any());
    }

    @Test
    @DisplayName("a revoked or already consumed item is skipped, which also makes a second pass a no-op")
    void aRevokedOrConsumedItemIsSkipped() {
        StudentAccount account = account(true);
        InventoryItemEntity revoked = known(account, PAST, null);
        revoked.revoke();
        InventoryItemEntity done = known(account, PAST, null);
        assertTrue(service.expireItem(done.getId()));

        assertFalse(service.expireItem(revoked.getId()));
        assertFalse(service.expireItem(done.getId()));

        verify(transitions, times(1)).recordExpired(any(), any());
        verify(outbox, times(1)).append(any());
    }

    @Test
    @DisplayName("an item that is not due yet is left alone, and the exact end instant is due")
    void anItemNotDueYetIsLeftAlone() {
        StudentAccount account = account(true);
        InventoryItemEntity later = known(account, NOW.plusMillis(1), null);
        InventoryItemEntity exact = known(account, NOW, null);

        assertFalse(service.expireItem(later.getId()));
        assertTrue(service.expireItem(exact.getId()));

        assertEquals(ItemStatus.AVAILABLE, later.getStatus());
        assertEquals(ItemStatus.CONSUMED, exact.getStatus());
    }

    @Test
    @DisplayName("an item with charges is never expired, however old: the service leaves it alone")
    void anItemWithChargesIsNeverExpired() {
        StudentAccount account = account(true);
        InventoryItemEntity shield = InventoryItemEntity.create(account.getAccountId(), "system",
                new ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot("cat", "Shield", "SHIELD", "ABSORB_FAILURE",
                        ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope.ALL, "ord-1", 2, null, null, null, null, true));
        when(items.findById(shield.getId())).thenReturn(Optional.of(shield));
        when(items.lockById(shield.getId())).thenReturn(Optional.of(shield));

        assertFalse(service.expireItem(shield.getId()));

        assertEquals(ItemStatus.AVAILABLE, shield.getStatus());
        assertEquals(Integer.valueOf(2), shield.getRemainingUses());
        verify(outbox, never()).append(any());
    }

    @Test
    @DisplayName("a missing item is skipped without locking any account")
    void aMissingItemIsSkippedWithoutLocking() {
        UUID missing = UUID.randomUUID();
        when(items.findById(missing)).thenReturn(Optional.empty());

        assertFalse(service.expireItem(missing));

        verify(accounts, never()).lockById(any());
        verifyNoInteractions(outbox, transitions);
    }

    @Test
    @DisplayName("a failure after the item changed bubbles up so the transaction rolls back")
    void aFailureWhileWritingBubblesUp() {
        StudentAccount account = account(true);
        InventoryItemEntity item = known(account, PAST, null);
        doAnswer(call -> {
            throw new IllegalStateException("outbox down");
        }).when(outbox).append(any());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(IllegalStateException.class, () -> service.expireItem(item.getId()));
            assertTrue(audit.lines("ITEM_EXPIRED").isEmpty());
        }
        assertTrue(OrganizationContext.current().isEmpty(), "the context is closed even when it fails");
    }

    // ---------- InventoryExpirationScheduler ----------

    @Test
    @DisplayName("the job expires each item in its own transaction and a failure does not stop the rest")
    void theJobIsolatesFailuresAndCountsEachResult() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        InventoryExpirationService expiration = mock(InventoryExpirationService.class);
        UUID first = UUID.randomUUID();
        UUID broken = UUID.randomUUID();
        UUID reserved = UUID.randomUUID();
        when(items.findExpiredIds(NOW, 50)).thenReturn(List.of(first, broken, reserved));
        when(expiration.expireItem(first)).thenReturn(true);
        when(expiration.expireItem(broken)).thenThrow(new IllegalStateException("database down"));
        when(expiration.expireItem(reserved)).thenReturn(false);
        InventoryExpirationScheduler job = new InventoryExpirationScheduler(new TransactionTemplate(manager),
                expiration, items, clock, 50, metrics);

        InventoryExpirationRun run = job.expireDueItems();

        assertEquals(new InventoryExpirationRun(3, 1, 1), run);
        verify(expiration).expireItem(reserved);
        verify(manager).rollback(any());
        assertEquals(1, runCount("completed"));
        assertEquals(0, runCount("failed"));
        assertEquals(1, itemCount("expired"));
        assertEquals(1, itemCount("failed"));
        assertEquals(1, itemCount("skipped"));
    }

    @Test
    @DisplayName("a run that cannot list is counted as failed and the error is not swallowed")
    void aRunThatCannotListIsCountedAsFailed() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(items.findExpiredIds(any(), anyInt())).thenThrow(new IllegalStateException("no database"));
        InventoryExpirationScheduler job = new InventoryExpirationScheduler(new TransactionTemplate(manager),
                mock(InventoryExpirationService.class), items, clock, 10, metrics);

        assertThrows(IllegalStateException.class, job::expireDueItems);

        assertEquals(1, runCount("failed"));
        assertEquals(0, runCount("completed"));
    }

    @Test
    @DisplayName("the batch is bounded: the job asks for batch-size ids and nothing else")
    void theBatchIsBounded() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        InventoryExpirationService expiration = mock(InventoryExpirationService.class);
        when(items.findExpiredIds(NOW, 2)).thenReturn(List.of(UUID.randomUUID(), UUID.randomUUID()));
        InventoryExpirationScheduler job = new InventoryExpirationScheduler(new TransactionTemplate(manager),
                expiration, items, clock, 2, metrics);

        InventoryExpirationRun run = job.expireDueItems();

        assertEquals(2, run.listed());
        verify(items).findExpiredIds(NOW, 2);
        verify(expiration, times(2)).expireItem(any());
    }

    @Test
    @DisplayName("a batch made only of failures logs one WARN; a shorter one does not")
    void aSaturatedBatchIsReported() {
        assertEquals(1, saturationWarnings(2, 2, 2));
        assertEquals(0, saturationWarnings(2, 2, 1));
        assertEquals(0, saturationWarnings(5, 2, 2));
    }

    @Test
    @DisplayName("a batch size that is not positive stops the application from starting")
    void aNonPositiveBatchSizeIsRejected() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);

        assertThrows(IllegalArgumentException.class, () -> new InventoryExpirationScheduler(
                new TransactionTemplate(manager), mock(InventoryExpirationService.class), items, clock, 0, metrics));
    }

    @Test
    @DisplayName("the configured job opens every transaction as REQUIRES_NEW and READ COMMITTED")
    void theConfiguredJobUsesRequiresNewAndReadCommitted() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        InventoryExpirationService expiration = mock(InventoryExpirationService.class);
        UUID due = UUID.randomUUID();
        when(items.findExpiredIds(any(), anyInt())).thenReturn(List.of(due));
        when(expiration.expireItem(due)).thenReturn(true);
        InventoryExpirationScheduler job = new InventoryExpirationConfiguration()
                .inventoryExpirationScheduler(manager, expiration, items, clock, 100, metrics);

        job.expireDueItems();

        ArgumentCaptor<TransactionDefinition> definitions = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(manager, times(2)).getTransaction(definitions.capture());
        assertTrue(definitions.getAllValues().stream().allMatch(definition ->
                definition.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW
                        && definition.getIsolationLevel() == TransactionDefinition.ISOLATION_READ_COMMITTED));
    }

    private int saturationWarnings(int batchSize, int listed, int failed) {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        InventoryExpirationService expiration = mock(InventoryExpirationService.class);
        List<UUID> due = new ArrayList<>();
        for (int i = 0; i < listed; i++) {
            UUID id = UUID.randomUUID();
            due.add(id);
            if (i < failed) {
                when(expiration.expireItem(id)).thenThrow(new IllegalStateException("down"));
            } else {
                when(expiration.expireItem(id)).thenReturn(true);
            }
        }
        when(items.findExpiredIds(NOW, batchSize)).thenReturn(due);
        InventoryExpirationScheduler job = new InventoryExpirationScheduler(new TransactionTemplate(manager),
                expiration, items, clock, batchSize, metrics);
        try (LogCapture logs = LogCapture.start(InventoryExpirationScheduler.class, Level.WARN)) {
            job.expireDueItems();
            return (int) logs.lines(Level.WARN).stream()
                    .filter(line -> line.message().contains("saturated")).count();
        }
    }

    private double runCount(String result) {
        return registry.get(InventoryMetrics.EXPIRATION_RUNS).tag("result", result).counter().count();
    }

    private double itemCount(String result) {
        return registry.get(InventoryMetrics.EXPIRATION_ITEMS).tag("result", result).counter().count();
    }

    private StudentAccount account(boolean active) {
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(UUID.randomUUID());
        when(account.getKey()).thenReturn(new AccountKey(STUDENT, COHORT));
        when(account.getOrganizationId()).thenReturn(UUID.randomUUID().toString());
        when(account.isActive()).thenReturn(active);
        when(accounts.lockById(account.getAccountId())).thenReturn(account);
        return account;
    }

    private InventoryItemEntity known(StudentAccount account, Instant end, EquipmentRow row) {
        return known(account, end, row, null);
    }

    private InventoryItemEntity known(StudentAccount account, Instant end, EquipmentRow row, UUID reuseId) {
        InventoryItemEntity item = InventoryItemExpireTest.timeBased(end);
        if (reuseId != null) {
            setId(item, reuseId);
        }
        if (row != null) {
            item.equip(row);
        }
        setAccount(item, account.getAccountId());
        when(items.findById(item.getId())).thenReturn(Optional.of(item));
        when(items.lockById(item.getId())).thenReturn(Optional.of(item));
        return item;
    }

    private static void setId(InventoryItemEntity item, UUID id) {
        set(item, "id", id);
    }

    private static void setAccount(InventoryItemEntity item, UUID accountId) {
        set(item, "accountId", accountId);
    }

    private static void set(InventoryItemEntity item, String field, Object value) {
        try {
            java.lang.reflect.Field target = InventoryItemEntity.class.getDeclaredField(field);
            target.setAccessible(true);
            target.set(item, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
