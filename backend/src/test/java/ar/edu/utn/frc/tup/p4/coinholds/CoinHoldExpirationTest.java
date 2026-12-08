package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.CoinHoldExpirationConfiguration;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldEventType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldExpirationRun;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldExpirationService;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldEventWriter;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldExpirationScheduler;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldExpirationServiceImpl;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import org.slf4j.event.Level;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.slf4j.MDC;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** TTL expiration of coin holds: expireHold and the job that drives it, with persons 1 and 8 as doubles. */
class CoinHoldExpirationTest {
    private static final String STUDENT = "student-1";
    private static final String COURSE = "course-1";
    private static final Instant NOW = Instant.parse("2026-10-04T12:00:00Z");
    private static final Instant PAST = Instant.parse("2026-10-04T11:59:00Z");
    private static final Instant FUTURE = Instant.parse("2026-10-04T12:05:00Z");

    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final CoinHoldRepository holds = mock(CoinHoldRepository.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper().findAndRegisterModules();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CoinHoldMetrics metrics = new CoinHoldMetrics(registry);
    private final CoinHoldExpirationServiceImpl service = new CoinHoldExpirationServiceImpl(accounts, holds,
            new CoinHoldEventWriter(outbox, mapper), clock, new AuditLogger());

    // ---------- expireHold ----------

    @Test
    void anOverdueHoldIsReleasedAndHoldExpiredIsWrittenWithoutLedger() throws Exception {
        StudentAccountStub account = locked("500.00", "150.00");
        CoinHoldEntity hold = hold(account, "100.00", PAST);

        assertTrue(service.expireHold(hold.getId()));

        assertEquals(HoldStatus.RELEASED, hold.getStatus());
        assertEquals(HoldReleaseReason.TTL_EXPIRED, hold.getReleaseReason());
        assertEquals(SystemActor.systemUserId(), hold.getLastUpdatedUser());
        assertEquals(new BigDecimal("50.00"), account.getReservedBalance());
        assertEquals(new BigDecimal("500.00"), account.getTotalBalance());
        InOrder order = inOrder(holds, accounts, outbox);
        order.verify(holds).findById(hold.getId());
        order.verify(accounts).lockById(account.getAccountId());
        order.verify(holds).lockById(hold.getId());
        order.verify(accounts).saveLocked(account);
        ArgumentCaptor<OutboxMessage> event = ArgumentCaptor.forClass(OutboxMessage.class);
        order.verify(outbox).append(event.capture());
        OutboxMessage message = event.getValue();
        assertEquals(CoinHoldEventType.HOLD_EXPIRED.name(), message.getEventType());
        assertEquals(AggregateTopicResolver.AGGREGATE_COIN_HOLD, message.getAggregateType());
        assertEquals(hold.getId().toString(), message.getAggregateId());
        assertEquals(STUDENT + ":" + COURSE, message.getPartitionKey());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertNull(payload.get("correlationId"));
        assertEquals(hold.getId().toString(), payload.get("hold_id").asText());
        assertEquals(STUDENT, payload.get("student_id").asText());
        assertEquals(COURSE, payload.get("course_id").asText());
        assertEquals(hold.getOrderId(), payload.get("order_id").asText());
        assertEquals("AUCTION_BID", payload.get("order_type").asText());
        assertEquals(0, new BigDecimal("100.00").compareTo(payload.get("amount").decimalValue()));
        assertEquals("RELEASED", payload.get("status").asText());
        assertEquals("TTL_EXPIRED", payload.get("release_reason").asText());
        assertEquals("2026-10-04T11:59:00Z", payload.get("expires_at").asText());
        assertEquals("2026-10-04T12:00:00Z", payload.get("expired_at").asText());
    }

    @Test
    void anExpiredHoldLeavesOneAuditLineWithItsAccountOrderAndAmount() {
        StudentAccountStub account = locked("500.00", "150.00");
        CoinHoldEntity hold = hold(account, "100.00", PAST);

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertTrue(service.expireHold(hold.getId()));
            lines = audit.lines("HOLD_EXPIRE");
        }

        assertEquals(1, lines.size());
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("SYSTEM", fields.get("actorType"), "the job, not a person or a service");
        assertEquals(account.getAccountId().toString(), fields.get("accountId"));
        assertEquals(hold.getId().toString(), fields.get("reference"));
        assertEquals("SUCCESS", fields.get("result"));
        assertEquals("TTL_EXPIRED", fields.get("reason"));
        assertEquals(hold.getOrderId(), fields.get("orderId"));
        assertEquals("AUCTION_BID", fields.get("orderType"));
        assertEquals("100.00", fields.get("amount"));
    }

    @Test
    void theExpireLineIsWrittenOnlyWhenTheHoldTransactionCommits() {
        StudentAccountStub account = locked("500.00", "150.00");
        CoinHoldEntity hold = hold(account, "100.00", PAST);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            openTransaction();
            assertTrue(service.expireHold(hold.getId()));
            assertTrue(audit.lines("HOLD_EXPIRE").isEmpty(), "nothing before the commit of this hold");

            commit();
            assertEquals(1, audit.lines("HOLD_EXPIRE").size());
        }
    }

    @Test
    void anExpirationRolledBackLeavesNoLine() {
        StudentAccountStub account = locked("500.00", "150.00");
        CoinHoldEntity hold = hold(account, "100.00", PAST);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            openTransaction();
            assertTrue(service.expireHold(hold.getId()));
            rollback();
            assertTrue(audit.lines("HOLD_EXPIRE").isEmpty(), "the hold's transaction failed after expiring it");
        }
    }

    /** Opens a real transaction's synchronization, as the caller's transaction would. */
    private static void openTransaction() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    /** Runs the afterCommit callbacks and closes the synchronization. */
    private static void commit() {
        List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
        rollback();
        synchronizations.forEach(TransactionSynchronization::afterCommit);
    }

    /** Closes the synchronization without committing: nothing registered for the commit runs. */
    private static void rollback() {
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @AfterEach
    void closeSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            rollback();
        }
    }

    @Test
    void aHoldThatIsNotDueYetLeavesNoAuditLine() {
        StudentAccountStub account = locked("500.00", "100.00");
        CoinHoldEntity hold = hold(account, "100.00", NOW.plusSeconds(60));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertFalse(service.expireHold(hold.getId()));
            assertTrue(audit.lines("HOLD_EXPIRE").isEmpty());
        }
    }

    @Test
    void aHoldThatIsNotDueYetIsLeftAlone() {
        StudentAccountStub account = locked("500.00", "100.00");
        CoinHoldEntity hold = hold(account, "100.00", FUTURE);

        assertFalse(service.expireHold(hold.getId()));

        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertNothingChanged(account, "100.00");
    }

    @Test
    void aHoldExpiringExactlyNowIsNotDueYet() {
        StudentAccountStub account = locked("500.00", "100.00");
        CoinHoldEntity hold = hold(account, "100.00", NOW);

        assertFalse(service.expireHold(hold.getId()));

        assertNothingChanged(account, "100.00");
    }

    @Test
    void aHoldResolvedBeforeTheLockIsSkippedWithoutError() {
        StudentAccountStub account = locked("400.00", "0.00");
        CoinHoldEntity hold = hold(account, "100.00", PAST);
        hold.commit(SystemActor.systemUserId());

        assertFalse(service.expireHold(hold.getId()));

        assertEquals(HoldStatus.COMMITTED, hold.getStatus());
        assertNothingChanged(account, "0.00");
    }

    @Test
    void aMissingHoldIsSkippedWithoutLockingAnyAccount() {
        UUID missing = UUID.randomUUID();
        when(holds.findById(missing)).thenReturn(Optional.empty());

        assertFalse(service.expireHold(missing));

        verify(accounts, never()).lockById(any());
        verify(holds, never()).lockById(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void reservedBalanceBelowTheHoldIsACriticalErrorNotClamped() {
        StudentAccountStub account = locked("500.00", "60.00");
        CoinHoldEntity hold = hold(account, "100.00", PAST);

        UncoveredHoldLogs.assertUncovered(() -> service.expireHold(hold.getId()), hold);

        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertNothingChanged(account, "60.00");
    }

    // ---------- CoinHoldExpirationScheduler ----------

    @Test
    void theJobExpiresEachDueHoldInItsOwnTransactionAndIsolatesFailures() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        CoinHoldExpirationService coinHolds = mock(CoinHoldExpirationService.class);
        UUID first = UUID.randomUUID();
        UUID broken = UUID.randomUUID();
        UUID resolved = UUID.randomUUID();
        when(holds.findExpiredPendingIds(NOW, 50)).thenReturn(List.of(first, broken, resolved));
        when(coinHolds.expireHold(first)).thenReturn(true);
        when(coinHolds.expireHold(broken)).thenThrow(new IllegalStateException("database down"));
        when(coinHolds.expireHold(resolved)).thenReturn(false);
        CoinHoldExpirationScheduler job = new CoinHoldExpirationScheduler(new TransactionTemplate(manager),
                coinHolds, holds, clock, 50, metrics);

        CoinHoldExpirationRun run = job.expireDueHolds();

        assertEquals(new CoinHoldExpirationRun(3, 1, 1), run);
        assertEquals(1, registry.get(CoinHoldMetrics.EXPIRATION_RUNS).tag("result", "completed").counter().count());
        assertEquals(1, registry.get(CoinHoldMetrics.EXPIRATION_HOLDS).tag("result", "expired").counter().count());
        assertEquals(1, registry.get(CoinHoldMetrics.EXPIRATION_HOLDS).tag("result", "failed").counter().count());
        assertEquals(1, registry.get(CoinHoldMetrics.EXPIRATION_HOLDS).tag("result", "skipped").counter().count());
        verify(coinHolds).expireHold(resolved);
        verify(manager).rollback(any());
        assertNull(MDC.get("requestId"));
    }

    @Test
    void theConfiguredJobOpensEveryTransactionAsRequiresNewAndReadCommitted() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        CoinHoldExpirationService coinHolds = mock(CoinHoldExpirationService.class);
        UUID due = UUID.randomUUID();
        when(holds.findExpiredPendingIds(any(), anyInt())).thenReturn(List.of(due));
        when(coinHolds.expireHold(due)).thenReturn(true);
        CoinHoldExpirationScheduler job = new CoinHoldExpirationConfiguration()
                .coinHoldExpirationScheduler(manager, coinHolds, holds, 100, metrics);

        job.expireDueHolds();

        ArgumentCaptor<TransactionDefinition> definitions = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(manager, times(2)).getTransaction(definitions.capture());
        assertTrue(definitions.getAllValues().stream().allMatch(definition ->
                definition.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW
                        && definition.getIsolationLevel() == TransactionDefinition.ISOLATION_READ_COMMITTED));
    }

    @Test
    void aBatchMadeOnlyOfFailuresIsReportedAsSaturated() {
        assertEquals(1, saturationWarnings(2, 2, 2));
    }

    @Test
    void aBatchWithSomeSuccessIsNotReportedAsSaturated() {
        assertEquals(0, saturationWarnings(2, 2, 1));
    }

    /** A shorter batch hides no other expired hold, so failing entirely is not a saturation. */
    @Test
    void aShorterBatchMadeOnlyOfFailuresIsNotReportedAsSaturated() {
        assertEquals(0, saturationWarnings(5, 2, 2));
    }

    @Test
    void anEmptyBatchDoesNothing() {
        CoinHoldExpirationService coinHolds = mock(CoinHoldExpirationService.class);
        when(holds.findExpiredPendingIds(any(), anyInt())).thenReturn(List.of());
        CoinHoldExpirationScheduler job = new CoinHoldExpirationScheduler(
                new TransactionTemplate(mock(PlatformTransactionManager.class)), coinHolds, holds, clock, 50, metrics);

        assertEquals(new CoinHoldExpirationRun(0, 0, 0), job.expireDueHolds());

        verifyNoInteractions(coinHolds);
    }

    @Test
    void aRunThatCannotListTheHoldsIsCountedAsFailedAndRethrown() {
        when(holds.findExpiredPendingIds(any(), anyInt())).thenThrow(new IllegalStateException("database down"));
        CoinHoldExpirationScheduler job = new CoinHoldExpirationScheduler(
                new TransactionTemplate(mock(PlatformTransactionManager.class)),
                mock(CoinHoldExpirationService.class), holds, clock, 50, metrics);

        assertThrows(IllegalStateException.class, job::expireDueHolds);

        assertEquals(1, registry.get(CoinHoldMetrics.EXPIRATION_RUNS).tag("result", "failed").counter().count());
        assertEquals(0, registry.get(CoinHoldMetrics.EXPIRATION_RUNS).tag("result", "completed").counter().count());
        assertNull(MDC.get("requestId"));
    }

    @Test
    void aNonPositiveBatchSizeStopsTheStartup() {
        assertThrows(IllegalArgumentException.class, () -> new CoinHoldExpirationScheduler(
                new TransactionTemplate(mock(PlatformTransactionManager.class)),
                mock(CoinHoldExpirationService.class), holds, clock, 0, metrics));
    }

    /** Runs a batch of listed holds where the first ones fail, and counts the saturation WARNs. */
    private long saturationWarnings(int batchSize, int listed, int failing) {
        try (LogCapture captured = LogCapture.start(CoinHoldExpirationScheduler.class, Level.WARN)) {
            CoinHoldExpirationService coinHolds = mock(CoinHoldExpirationService.class);
            List<UUID> due = Stream.generate(UUID::randomUUID).limit(listed).toList();
            when(holds.findExpiredPendingIds(any(), anyInt())).thenReturn(due);
            when(coinHolds.expireHold(any())).thenReturn(true);
            due.subList(0, failing).forEach(id ->
                    when(coinHolds.expireHold(id)).thenThrow(new IllegalStateException("database down")));
            CoinHoldExpirationScheduler job = new CoinHoldExpirationScheduler(
                    new TransactionTemplate(mock(PlatformTransactionManager.class)), coinHolds, holds, clock,
                    batchSize, metrics);

            assertEquals(new CoinHoldExpirationRun(listed, listed - failing, failing), job.expireDueHolds());
            return captured.lines(Level.WARN).stream()
                    .filter(line -> line.message().contains("saturated"))
                    .count();
        }
    }

    private StudentAccountStub locked(String total, String reserved) {
        StudentAccountStub account = new StudentAccountStub(STUDENT, COURSE, true, total, reserved);
        when(accounts.lockById(account.getAccountId())).thenReturn(account);
        return account;
    }

    private CoinHoldEntity hold(StudentAccountStub account, String amount, Instant expiresAt) {
        CoinHoldEntity hold = CoinHoldEntity.create(new HoldOwner(account.getAccountId(), STUDENT, COURSE),
                new HoldOrder(UUID.randomUUID().toString(), HoldOrderType.AUCTION_BID, new BigDecimal(amount)),
                expiresAt, SystemActor.systemUserId());
        when(holds.findById(hold.getId())).thenReturn(Optional.of(hold));
        when(holds.lockById(hold.getId())).thenReturn(Optional.of(hold));
        return hold;
    }

    private void assertNothingChanged(StudentAccountStub account, String reserved) {
        assertEquals(new BigDecimal(reserved), account.getReservedBalance());
        verify(accounts, never()).saveLocked(any());
        verify(outbox, never()).append(any());
    }
}
