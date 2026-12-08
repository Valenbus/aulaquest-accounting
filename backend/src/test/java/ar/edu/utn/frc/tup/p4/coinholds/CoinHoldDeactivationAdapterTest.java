package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldEventType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldDeactivationAdapter;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldEventWriter;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Release of every PENDING coin hold when person 1 deactivates an account. */
class CoinHoldDeactivationAdapterTest {
    private static final String STUDENT = "student-1";
    private static final String COURSE = "course-1";
    private static final Instant NOW = Instant.parse("2026-10-03T12:00:00Z");
    private static final String ACTION = "HOLDS_RELEASED_BY_DEACTIVATION";
    private static final String UNENROLL_EVENT = "event-unenrolled";
    private static final AccountDeactivationContext UNENROLLED =
            AccountDeactivationContext.unenrolled(UNENROLL_EVENT, "courses");

    private final CoinHoldRepository holds = mock(CoinHoldRepository.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper().findAndRegisterModules();
    private final CoinHoldDeactivationAdapter adapter = new CoinHoldDeactivationAdapter(holds,
            new CoinHoldEventWriter(outbox, mapper), Clock.fixed(NOW, ZoneOffset.UTC), new AuditLogger());

    @Test
    void releasesEveryPendingHoldAndLeavesNoReservedBalance() throws Exception {
        StudentAccountStub account = new StudentAccountStub(STUDENT, COURSE, true, "500.00", "150.50");
        CoinHoldEntity first = pending(account, "order-1", HoldOrderType.DIRECT_PURCHASE, "100.00");
        CoinHoldEntity second = pending(account, "order-2", HoldOrderType.AUCTION_BID, "50.50");
        when(holds.lockPendingByAccount(account.getAccountId())).thenReturn(List.of(first, second));

        adapter.releaseForDeactivation(account, AccountDeactivationContext.archived());

        assertEquals(0, account.getReservedBalance().signum());
        assertEquals(new BigDecimal("500.00"), account.getTotalBalance());
        for (CoinHoldEntity hold : List.of(first, second)) {
            assertEquals(HoldStatus.RELEASED, hold.getStatus());
            assertEquals(HoldReleaseReason.ACCOUNT_DEACTIVATED, hold.getReleaseReason());
            assertEquals(SystemActor.systemUserId(), hold.getLastUpdatedUser());
        }
        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox, times(2)).append(captor.capture());
        OutboxMessage message = captor.getAllValues().get(0);
        assertEquals(CoinHoldEventType.HOLD_RELEASED.name(), message.getEventType());
        assertEquals(AggregateTopicResolver.AGGREGATE_COIN_HOLD, message.getAggregateType());
        assertEquals(first.getId().toString(), message.getAggregateId());
        assertEquals(STUDENT + ":" + COURSE, message.getPartitionKey());
        assertNotEquals(message.getEventId(), captor.getAllValues().get(1).getEventId());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertTrue(payload.get("correlation_id").isNull());
        assertEquals(first.getId().toString(), payload.get("hold_id").asText());
        assertEquals("order-1", payload.get("order_id").asText());
        assertEquals("DIRECT_PURCHASE", payload.get("order_type").asText());
        assertEquals(0, new BigDecimal("100.00").compareTo(payload.get("amount").decimalValue()));
        assertEquals("RELEASED", payload.get("status").asText());
        assertEquals("ACCOUNT_DEACTIVATED", payload.get("release_reason").asText());
        assertEquals(NOW, Instant.parse(payload.get("released_at").asText()));
    }

    @Test
    void anAccountWithoutPendingHoldsChangesNothing() {
        StudentAccountStub account = new StudentAccountStub(STUDENT, COURSE, true, "500.00", "0.00");
        when(holds.lockPendingByAccount(account.getAccountId())).thenReturn(List.of());

        adapter.releaseForDeactivation(account, AccountDeactivationContext.archived());

        assertEquals(0, account.getReservedBalance().signum());
        verify(outbox, never()).append(any());
    }

    @Test
    void reservedBalanceAbovePendingHoldsIsACriticalErrorNotAdjusted() {
        StudentAccountStub account = new StudentAccountStub(STUDENT, COURSE, true, "500.00", "150.00");
        when(holds.lockPendingByAccount(account.getAccountId()))
                .thenReturn(List.of(pending(account, "order-1", HoldOrderType.DIRECT_PURCHASE, "100.00")));

        assertThrows(IllegalStateException.class, () -> adapter.releaseForDeactivation(account, AccountDeactivationContext.archived()));
        assertEquals(new BigDecimal("50.00"), account.getReservedBalance());
    }

    @Test
    void reservedBalanceBelowPendingHoldsIsACriticalErrorNotClamped() {
        StudentAccountStub account = new StudentAccountStub(STUDENT, COURSE, true, "500.00", "120.00");
        CoinHoldEntity second = pending(account, "order-2", HoldOrderType.AUCTION_BID, "50.00");
        when(holds.lockPendingByAccount(account.getAccountId()))
                .thenReturn(List.of(pending(account, "order-1", HoldOrderType.DIRECT_PURCHASE, "100.00"), second));

        // The log names the second hold, the one reservedBalance no longer covers.
        UncoveredHoldLogs.assertUncovered(
                () -> adapter.releaseForDeactivation(account, AccountDeactivationContext.archived()), second);
        assertEquals(new BigDecimal("20.00"), account.getReservedBalance());
        assertEquals(HoldStatus.PENDING, second.getStatus());
    }

    // ---- auditoria ------------------------------------------------------------------------------

    @Test
    void anUnenrollmentLeavesOneLineWithCoursesAsActorAndHowManyHoldsItReleased() {
        StudentAccountStub account = new StudentAccountStub(STUDENT, COURSE, true, "500.00", "150.50");
        when(holds.lockPendingByAccount(account.getAccountId())).thenReturn(List.of(
                pending(account, "order-1", HoldOrderType.DIRECT_PURCHASE, "100.00"),
                pending(account, "order-2", HoldOrderType.AUCTION_BID, "50.50")));

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            adapter.releaseForDeactivation(account, UNENROLLED);
            lines = audit.lines(ACTION);
        }

        assertEquals(1, lines.size(), "una linea por baja, no una por hold");
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertAll(
                () -> assertEquals("SERVICE", fields.get("actorType")),
                () -> assertEquals("courses", fields.get("actor"), "el producer de Cursos"),
                () -> assertEquals(account.getAccountId().toString(), fields.get("accountId")),
                () -> assertEquals(UNENROLL_EVENT, fields.get("reference"), "el STUDENT_UNENROLLED"),
                () -> assertEquals("SUCCESS", fields.get("result")),
                () -> assertEquals("STUDENT_UNENROLLED", fields.get("deletionReason")),
                () -> assertEquals("2", fields.get("released")));
    }

    @Test
    void theArchiveJobLeavesTheLineWithSystemAsActor() {
        StudentAccountStub account = new StudentAccountStub(STUDENT, COURSE, true, "500.00", "100.00");
        when(holds.lockPendingByAccount(account.getAccountId()))
                .thenReturn(List.of(pending(account, "order-1", HoldOrderType.DIRECT_PURCHASE, "100.00")));

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            adapter.releaseForDeactivation(account, AccountDeactivationContext.archived());
            lines = audit.lines(ACTION);
        }

        assertEquals(1, lines.size());
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertAll(
                () -> assertEquals("SYSTEM", fields.get("actorType"), "el archivado es un job"),
                () -> assertEquals(SystemActor.systemUserId(), fields.get("actor")),
                () -> assertEquals("-", fields.get("reference"), "el archivado todavia no pasa el eventId"),
                () -> assertEquals("COURSE_ARCHIVED", fields.get("deletionReason")),
                () -> assertEquals("1", fields.get("released")));
    }

    @Test
    void aDeactivationWithoutPendingHoldsLeavesNoLine() {
        StudentAccountStub account = new StudentAccountStub(STUDENT, COURSE, true, "500.00", "0.00");
        when(holds.lockPendingByAccount(account.getAccountId())).thenReturn(List.of());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            adapter.releaseForDeactivation(account, UNENROLLED);
            assertTrue(audit.lines(ACTION).isEmpty(), "no se libero ningun hold");
        }
    }

    @Test
    void aCriticalMismatchLeavesNoLine() {
        StudentAccountStub account = new StudentAccountStub(STUDENT, COURSE, true, "500.00", "150.00");
        when(holds.lockPendingByAccount(account.getAccountId()))
                .thenReturn(List.of(pending(account, "order-1", HoldOrderType.DIRECT_PURCHASE, "100.00")));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(IllegalStateException.class, () -> adapter.releaseForDeactivation(account, UNENROLLED));
            assertTrue(audit.lines(ACTION).isEmpty(), "la baja se corta y se revierte");
        }
    }

    @Test
    void theLineIsWrittenOnlyWhenTheDeactivationCommits() {
        StudentAccountStub account = new StudentAccountStub(STUDENT, COURSE, true, "500.00", "100.00");
        when(holds.lockPendingByAccount(account.getAccountId()))
                .thenReturn(List.of(pending(account, "order-1", HoldOrderType.DIRECT_PURCHASE, "100.00")));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            openTransaction();
            adapter.releaseForDeactivation(account, UNENROLLED);
            assertTrue(audit.lines(ACTION).isEmpty(), "nothing before the commit of the deactivation");

            commit();
            assertEquals(1, audit.lines(ACTION).size());
        }
    }

    @Test
    void aDeactivationRolledBackAfterReleasingLeavesNoLine() {
        StudentAccountStub account = new StudentAccountStub(STUDENT, COURSE, true, "500.00", "100.00");
        when(holds.lockPendingByAccount(account.getAccountId()))
                .thenReturn(List.of(pending(account, "order-1", HoldOrderType.DIRECT_PURCHASE, "100.00")));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            openTransaction();
            adapter.releaseForDeactivation(account, UNENROLLED);
            rollback();
            assertTrue(audit.lines(ACTION).isEmpty(), "a later step of the deactivation failed");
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

    private static CoinHoldEntity pending(StudentAccountStub account, String order, HoldOrderType type,
                                          String amount) {
        return CoinHoldEntity.create(new HoldOwner(account.getAccountId(), STUDENT, COURSE),
                new HoldOrder(order, type, new BigDecimal(amount)), NOW.plusSeconds(300), SystemActor.systemUserId());
    }
}
