package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.lifeholds.LifeHoldEventType;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldDeactivationAdapter;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldEventWriter;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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

/** Release of every PENDING life hold when person 1 deactivates an account. */
class LifeHoldDeactivationAdapterTest {
    private static final String STUDENT = "student-1";
    private static final String COURSE = "course-1";
    private static final Instant NOW = Instant.parse("2026-09-27T12:00:00Z");
    private static final String ACTION = "LIFE_HOLDS_RELEASED_BY_DEACTIVATION";
    private static final String UNENROLL_EVENT = "event-unenrolled";
    private static final AccountDeactivationContext UNENROLLED =
            AccountDeactivationContext.unenrolled(UNENROLL_EVENT, "courses");

    private final LifeHoldRepository holds = mock(LifeHoldRepository.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper().findAndRegisterModules();
    private final LifeHoldDeactivationAdapter adapter = new LifeHoldDeactivationAdapter(holds,
            new LifeHoldEventWriter(outbox, mapper), Clock.fixed(NOW, ZoneOffset.UTC), new AuditLogger());

    @Test
    void releasesEveryPendingHoldAndLeavesNoReservedLives() throws Exception {
        LifeAccountStub account = new LifeAccountStub(STUDENT, COURSE, true, 3, 2);
        LifeHoldEntity first = pending(account, "chl-1");
        LifeHoldEntity second = pending(account, "chl-2");
        when(holds.lockPendingByAccount(account.getAccountId())).thenReturn(List.of(first, second));

        adapter.releaseForDeactivation(account, UNENROLLED);

        assertEquals(0, account.getReservedLives());
        for (LifeHoldEntity hold : List.of(first, second)) {
            assertEquals(LifeHoldStatus.RELEASED, hold.getStatus());
            assertEquals(LifeHoldReleaseReason.ACCOUNT_DEACTIVATED, hold.getReleaseReason());
            assertEquals(SystemActor.systemUserId(), hold.getLastUpdatedUser());
        }
        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox, times(2)).append(captor.capture());
        OutboxMessage message = captor.getAllValues().get(0);
        assertEquals(LifeHoldEventType.LIFE_HOLD_RELEASED.name(), message.getEventType());
        assertEquals(AggregateTopicResolver.AGGREGATE_LIFE_HOLD, message.getAggregateType());
        assertEquals(first.getId().toString(), message.getAggregateId());
        assertEquals(STUDENT + ":" + COURSE, message.getPartitionKey());
        assertNotEquals(message.getEventId(), captor.getAllValues().get(1).getEventId());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertEquals(first.getId().toString(), payload.get("life_hold_id").asText());
        assertEquals("chl-1", payload.get("challenge_id").asText());
        assertEquals("RELEASED", payload.get("status").asText());
        assertEquals("ACCOUNT_DEACTIVATED", payload.get("release_reason").asText());
        assertEquals(NOW, Instant.parse(payload.get("released_at").asText()));
    }

    @Test
    void anAccountWithoutPendingHoldsChangesNothing() {
        LifeAccountStub account = new LifeAccountStub(STUDENT, COURSE, true, 3, 0);
        when(holds.lockPendingByAccount(account.getAccountId())).thenReturn(List.of());

        adapter.releaseForDeactivation(account, UNENROLLED);

        assertEquals(0, account.getReservedLives());
        verify(outbox, never()).append(any());
    }

    @Test
    void reservedLivesAbovePendingHoldsIsACriticalErrorNotAdjusted() {
        LifeAccountStub account = new LifeAccountStub(STUDENT, COURSE, true, 3, 2);
        when(holds.lockPendingByAccount(account.getAccountId())).thenReturn(List.of(pending(account, "chl-1")));

        assertThrows(IllegalStateException.class, () -> adapter.releaseForDeactivation(account, UNENROLLED));
    }

    @Test
    void reservedLivesBelowPendingHoldsIsACriticalErrorNotClamped() {
        LifeAccountStub account = new LifeAccountStub(STUDENT, COURSE, true, 3, 1);
        when(holds.lockPendingByAccount(account.getAccountId()))
                .thenReturn(List.of(pending(account, "chl-1"), pending(account, "chl-2")));

        assertThrows(IllegalStateException.class, () -> adapter.releaseForDeactivation(account, UNENROLLED));
        assertEquals(0, account.getReservedLives());
    }

    // ---- auditoria (G12-HU08 T12) -------------------------------------------------------------

    @Test
    void anUnenrollmentLeavesOneLineWithCoursesAsActorAndHowManyHoldsItReleased() {
        LifeAccountStub account = new LifeAccountStub(STUDENT, COURSE, true, 3, 2);
        when(holds.lockPendingByAccount(account.getAccountId()))
                .thenReturn(List.of(pending(account, "chl-1"), pending(account, "chl-2")));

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
        LifeAccountStub account = new LifeAccountStub(STUDENT, COURSE, true, 3, 1);
        when(holds.lockPendingByAccount(account.getAccountId())).thenReturn(List.of(pending(account, "chl-1")));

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
        LifeAccountStub account = new LifeAccountStub(STUDENT, COURSE, true, 3, 0);
        when(holds.lockPendingByAccount(account.getAccountId())).thenReturn(List.of());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            adapter.releaseForDeactivation(account, UNENROLLED);
            assertTrue(audit.lines(ACTION).isEmpty(), "no se libero ningun hold");
        }
    }

    @Test
    void aCriticalMismatchLeavesNoLine() {
        LifeAccountStub account = new LifeAccountStub(STUDENT, COURSE, true, 3, 2);
        when(holds.lockPendingByAccount(account.getAccountId())).thenReturn(List.of(pending(account, "chl-1")));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(IllegalStateException.class, () -> adapter.releaseForDeactivation(account, UNENROLLED));
            assertTrue(audit.lines(ACTION).isEmpty(), "la baja se corta y se revierte");
        }
    }

    private static LifeHoldEntity pending(LifeAccountStub account, String challenge) {
        return LifeHoldEntity.open(UUID.randomUUID(), account.getAccountId(), STUDENT, COURSE, challenge, SystemActor.systemUserId());
    }
}
