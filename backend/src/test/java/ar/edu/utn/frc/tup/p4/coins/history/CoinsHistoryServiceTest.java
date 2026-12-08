package ar.edu.utn.frc.tup.p4.coins.history;

import ar.edu.utn.frc.tup.p4.dtos.coins.ActorIdentity;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.HistoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerQueryService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsHistoryServiceImpl;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Cohort scoping and identity isolation of the history use case. */
@ExtendWith(MockitoExtension.class)
class CoinsHistoryServiceTest {

    private static final String COHORT = "course-42";
    private static final String STUDENT = "alumno-1";
    private static final String OTHER_STUDENT = "alumno-2";
    private static final String ADMIN = "admin-7";
    private static final UUID ACCOUNT = UUID.fromString("6a4f2127-4dc1-4f8d-b2a6-3f0ff3a5d1a2");

    @Mock
    private CoinsIdentityProvider identityProvider;
    @Mock
    private CoinsAccountPort accountPort;
    @Mock
    private LedgerQueryService ledgerQueryService;
    // The real helper: the tests read the line it writes.
    @Spy
    private AuditLogger auditLogger = new AuditLogger();

    @InjectMocks
    private CoinsHistoryServiceImpl service;

    @Test
    void ownHistoryResolvesStudentFromIdentityOnly() {
        LedgerHistoryQuery query = new LedgerHistoryQuery(0, 20, null, null);
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(STUDENT, Set.of("ALUMNO")));
        when(accountPort.findAccountIdByKey(STUDENT, COHORT)).thenReturn(Optional.of(ACCOUNT));
        LedgerEntryView row = new LedgerEntryView(UUID.randomUUID(), new BigDecimal("10.00"),
                new BigDecimal("10.00"), CoinMovementType.CHALLENGE_CREDIT, "ch-1", null,
                Instant.parse("2026-09-01T10:00:00Z"), null, null);
        when(ledgerQueryService.getLedgerForAccount(ACCOUNT, query))
                .thenReturn(new PageImpl<>(List.of(row)));

        LedgerHistoryPage page = service.currentStudentHistory(COHORT, query);

        assertEquals(1, page.content().size());
        verify(accountPort).findAccountIdByKey(STUDENT, COHORT);
        verify(ledgerQueryService).getLedgerForAccount(ACCOUNT, query);
    }

    @Test
    void ownHistoryNeverRunsKeyedLookupForAnyOtherStudent() {
        LedgerHistoryQuery query = new LedgerHistoryQuery(0, 20, null, null);
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(STUDENT, Set.of("ALUMNO")));
        when(accountPort.findAccountIdByKey(STUDENT, COHORT)).thenReturn(Optional.of(ACCOUNT));
        when(ledgerQueryService.getLedgerForAccount(ACCOUNT, query)).thenReturn(new PageImpl<>(List.of()));

        service.currentStudentHistory(COHORT, query);

        verify(accountPort, never()).findAccountIdByKey(OTHER_STUDENT, COHORT);
        verify(accountPort, never())
                .findAccountIdByKey(org.mockito.ArgumentMatchers.eq(OTHER_STUDENT),
                        org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void ownHistoryWithoutAccountIsNotYetProvisionedWithoutQueryingLedger() {
        LedgerHistoryQuery query = new LedgerHistoryQuery(2, 20, null, null);
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(STUDENT, Set.of("ALUMNO")));
        when(accountPort.findAccountIdByKey(STUDENT, COHORT)).thenReturn(Optional.empty());

        // Same answer as GET /me: the enrollment event may not have created the account yet.
        assertThrows(AccountNotYetProvisionedException.class, () -> service.currentStudentHistory(COHORT, query));
        verify(ledgerQueryService, never()).getLedgerForAccount(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void adminHistoryUsesExplicitStudentAndCohort() {
        LedgerHistoryQuery query = new LedgerHistoryQuery(0, 20, null, null);
        when(accountPort.findAccountIdByKey(OTHER_STUDENT, COHORT)).thenReturn(Optional.of(ACCOUNT));
        when(ledgerQueryService.getLedgerForAccount(ACCOUNT, query))
                .thenReturn(new PageImpl<>(List.of(), org.springframework.data.domain.PageRequest.of(0, 20), 0L));

        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(ADMIN, Set.of("ADMIN")));

        LedgerHistoryPage page = service.adminHistory(OTHER_STUDENT, COHORT, query);

        assertEquals(0, page.content().size());
        // The admin identity is read only for the audit line, never as the looked-up student.
        verify(accountPort, never()).findAccountIdByKey(ADMIN, COHORT);
    }

    @Test
    void anotherStudentsHistoryStaysForAnAdminWhateverThePermission() {
        // P1 of docs/identity-adoption-plan.md: the permission does not tell own from another's.
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(STUDENT, Set.of("STUDENT")));

        assertThrows(HistoryAccessDeniedException.class,
                () -> service.adminHistory(OTHER_STUDENT, COHORT, new LedgerHistoryQuery(0, 20, null, null)));
        verifyNoInteractions(accountPort);
    }

    @Test
    void everyAdminQueryIsAuditedWithItsActorAndResult() {
        LedgerHistoryQuery query = new LedgerHistoryQuery(1, 10, null, null);
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(ADMIN, Set.of("ADMIN")));
        when(accountPort.findAccountIdByKey(OTHER_STUDENT, COHORT)).thenReturn(Optional.of(ACCOUNT));
        when(ledgerQueryService.getLedgerForAccount(ACCOUNT, query))
                .thenReturn(new PageImpl<>(List.of(), org.springframework.data.domain.PageRequest.of(1, 10), 0L));
        List<String> lines;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            service.adminHistory(OTHER_STUDENT, COHORT, query);
            service.adminHistory(OTHER_STUDENT, COHORT, query);
            lines = captured.lines("COINS_HISTORY_QUERY");
        }

        assertEquals(2, lines.size());
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("USER", fields.get("actorType"));
        assertEquals(ADMIN, fields.get("actor"));
        assertEquals("ADMIN", fields.get("role"));
        assertEquals("SUCCESS", fields.get("result"));
        // An existing account without movements: an empty page, a success.
        assertEquals(ACCOUNT.toString(), fields.get("accountId"));
        assertEquals(OTHER_STUDENT, fields.get("studentId"));
        assertEquals(COHORT, fields.get("courseId"));
        assertEquals("1", fields.get("page"));
        assertEquals("10", fields.get("size"));
    }

    @Test
    void anAdminQueryNamesTheAccountItRead() {
        LedgerHistoryQuery query = new LedgerHistoryQuery(0, 20, null, null);
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(ADMIN, Set.of("ADMIN")));
        when(accountPort.findAccountIdByKey(OTHER_STUDENT, COHORT)).thenReturn(Optional.of(ACCOUNT));
        when(ledgerQueryService.getLedgerForAccount(ACCOUNT, query))
                .thenReturn(new PageImpl<>(List.of(), org.springframework.data.domain.PageRequest.of(0, 20), 0L));

        try (AuditLogCapture captured = AuditLogCapture.start()) {
            service.adminHistory(OTHER_STUDENT, COHORT, query);

            assertEquals(ACCOUNT.toString(),
                    AuditLogCapture.fields(captured.lines("COINS_HISTORY_QUERY").get(0)).get("accountId"));
        }
    }

    @Test
    void anAdminQueryThatFailsIsNotAuditedAsASuccess() {
        LedgerHistoryQuery query = new LedgerHistoryQuery(0, 20, null, null);
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(ADMIN, Set.of("ADMIN")));
        when(accountPort.findAccountIdByKey(OTHER_STUDENT, COHORT)).thenReturn(Optional.of(ACCOUNT));
        when(ledgerQueryService.getLedgerForAccount(ACCOUNT, query))
                .thenThrow(new IllegalStateException("database down"));

        try (AuditLogCapture captured = AuditLogCapture.start()) {
            assertThrows(IllegalStateException.class, () -> service.adminHistory(OTHER_STUDENT, COHORT, query));

            assertTrue(captured.lines("COINS_HISTORY_QUERY").isEmpty());
        }
    }

    @Test
    void ownHistoryIsNotAuditedAsAnAdministrativeQuery() {
        LedgerHistoryQuery query = new LedgerHistoryQuery(0, 20, null, null);
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(STUDENT, Set.of("ALUMNO")));
        when(accountPort.findAccountIdByKey(STUDENT, COHORT)).thenReturn(Optional.of(ACCOUNT));
        when(ledgerQueryService.getLedgerForAccount(ACCOUNT, query))
                .thenReturn(new PageImpl<>(List.of(), org.springframework.data.domain.PageRequest.of(0, 20), 0L));
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            service.currentStudentHistory(COHORT, query);

            assertEquals(0, captured.lines("COINS_HISTORY_QUERY").size());
        }
    }

    @Test
    void missingIdentityIsDenied() {
        when(identityProvider.currentActor())
                .thenThrow(new AuthenticationCredentialsNotFoundException("No verified gateway identity in the request context"));
        assertThrows(AuthenticationCredentialsNotFoundException.class,
                () -> service.currentStudentHistory(COHORT, new LedgerHistoryQuery(0, 20, null, null)));
    }

    @Test
    void adminHistoryOfAMissingAccountIsNotFoundAndAuditedAsRejected() {
        LedgerHistoryQuery query = new LedgerHistoryQuery(0, 20, null, null);
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(ADMIN, Set.of("ADMIN")));
        when(accountPort.findAccountIdByKey(OTHER_STUDENT, COHORT)).thenReturn(Optional.empty());

        try (AuditLogCapture captured = AuditLogCapture.start()) {
            // A mistyped studentId must not look like a student without movements.
            assertThrows(AccountNotFoundException.class, () -> service.adminHistory(OTHER_STUDENT, COHORT, query));

            List<String> lines = captured.lines("COINS_HISTORY_QUERY");
            assertEquals(1, lines.size());
            Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
            assertEquals("REJECTED", fields.get("result"));
            assertEquals("ACCOUNT_NOT_FOUND", fields.get("reason"));
            assertEquals(OTHER_STUDENT, fields.get("studentId"));
        }
        verify(ledgerQueryService, never())
                .getLedgerForAccount(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    // B9 of the 2026-11-04 audit: the reason of a reversal is free text written by the
    // ADMIN or the professor, may carry personal data and stays in the entry as an
    // audit trail (coins-reference.md, 2.2). The student does not see it.
    @Test
    void ownHistoryHidesTheReasonOfAReversalAndKeepsTheOthers() {
        LedgerHistoryQuery query = new LedgerHistoryQuery(0, 20, null, null);
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(STUDENT, Set.of("ALUMNO")));
        when(accountPort.findAccountIdByKey(STUDENT, COHORT)).thenReturn(Optional.of(ACCOUNT));
        when(ledgerQueryService.getLedgerForAccount(ACCOUNT, query))
                .thenReturn(new PageImpl<>(List.of(reversal(), grant())));

        LedgerHistoryPage page = service.currentStudentHistory(COHORT, query);

        assertEquals(null, page.content().get(0).description());
        assertEquals(CoinMovementType.COINS_REVERSAL, page.content().get(0).movementType());
        assertEquals(new BigDecimal("-10.00"), page.content().get(0).amount());
        // A manual grant keeps its reason: "el historial del alumno trae el motivo" (coins-reference.md, 12).
        assertEquals("Participacion en clase", page.content().get(1).description());
    }

    @Test
    void adminHistoryKeepsTheReasonOfAReversal() {
        LedgerHistoryQuery query = new LedgerHistoryQuery(0, 20, null, null);
        when(identityProvider.currentActor()).thenReturn(new ActorIdentity(ADMIN, Set.of("ADMIN")));
        when(accountPort.findAccountIdByKey(STUDENT, COHORT)).thenReturn(Optional.of(ACCOUNT));
        when(ledgerQueryService.getLedgerForAccount(ACCOUNT, query))
                .thenReturn(new PageImpl<>(List.of(reversal())));

        LedgerHistoryPage page = service.adminHistory(STUDENT, COHORT, query);

        assertEquals("Error de carga, alumno Juan Perez", page.content().get(0).description());
    }

    private static LedgerEntryView reversal() {
        return new LedgerEntryView(UUID.randomUUID(), new BigDecimal("-10.00"), BigDecimal.ZERO,
                CoinMovementType.COINS_REVERSAL, "ch-1", "Error de carga, alumno Juan Perez",
                Instant.parse("2026-09-02T10:00:00Z"), UUID.randomUUID(), null);
    }

    private static LedgerEntryView grant() {
        return new LedgerEntryView(UUID.randomUUID(), new BigDecimal("5.00"), new BigDecimal("5.00"),
                CoinMovementType.MANUAL_GRANT_CREDIT, "g-1", "Participacion en clase",
                Instant.parse("2026-09-01T10:00:00Z"), null, null);
    }
}
