package ar.edu.utn.frc.tup.p4.services.impl.audit;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailEntryView;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailPage;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailQuery;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.audit.InvalidAuditTrailQueryException;
import ar.edu.utn.frc.tup.p4.repositories.audit.AuditEntryReader;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AuditTrailServiceImplTest {

    private static final String ADMIN = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String STUDENT = "00000000-0000-4000-8000-0000000000b1";
    private static final String COURSE = "course-1";
    private static final UUID ACCOUNT = UUID.fromString("1b4e28ba-2fa1-11d2-883f-0016d3cca427");

    private final AccountIdentityProvider identity = mock(AccountIdentityProvider.class);
    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final AuditEntryReader reader = mock(AuditEntryReader.class);
    private final AuditTrailServiceImpl service =
            new AuditTrailServiceImpl(identity, accounts, reader, new AuditLogger());

    @BeforeEach
    void admin() {
        when(identity.currentActor()).thenReturn(new AuthenticatedActor(ADMIN, Set.of("ADMIN")));
    }

    @Test
    @DisplayName("Lee las lineas de la cuenta del alumno en ese curso, con la ventana y el paginado pedidos")
    void readsTheLinesOfTheAccountOfThatCourse() {
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(ACCOUNT);
        when(accounts.findOptionalByKey(new AccountKey(STUDENT, COURSE))).thenReturn(Optional.of(account));
        ZonedDateTime from = ZonedDateTime.parse("2026-10-01T00:00:00Z");
        AuditTrailEntryView line = new AuditTrailEntryView(UUID.randomUUID(), "COINS_REVERSAL", AuditActor.Type.USER,
                ADMIN, "ADMIN", null, AuditResult.SUCCESS, null, Map.of(), null, null, from);
        when(reader.findAccountPage(ACCOUNT, from, null, 1, 2)).thenReturn(List.of(line));
        when(reader.countAccountEntries(ACCOUNT, from, null)).thenReturn(3L);

        AuditTrailPage page = service.adminTrail(STUDENT, COURSE, new AuditTrailQuery(1, 2, from, null));

        assertEquals(List.of(line), page.content());
        assertEquals(1, page.page());
        assertEquals(2, page.size());
        assertEquals(3L, page.totalElements());
        assertEquals(2, page.totalPages());
    }

    @Test
    @DisplayName("SEC-03: sin el rol ADMIN el servicio rechaza aunque la ruta lo haya dejado pasar")
    void onlyAnAdminReadsTheTrail() {
        when(identity.currentActor()).thenReturn(new AuthenticatedActor(STUDENT, Set.of("STUDENT")));

        assertThrows(AccountAccessDeniedException.class,
                () -> service.adminTrail(STUDENT, COURSE, new AuditTrailQuery(0, 20, null, null)));
        verifyNoInteractions(accounts, reader);
    }

    @Test
    @DisplayName("Una cuenta que no existe es un 404, queda rechazada en la auditoria y no lee audit_entries")
    void aMissingAccountIsNotFound() {
        when(accounts.findOptionalByKey(any())).thenReturn(Optional.empty());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(AccountNotFoundException.class,
                    () -> service.adminTrail(STUDENT, COURSE, new AuditTrailQuery(0, 20, null, null)));

            List<String> lines = audit.lines("AUDIT_TRAIL_QUERY");
            assertEquals(1, lines.size(), "one line per rejected query");
            Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
            assertEquals("REJECTED", fields.get("result"));
            assertEquals("ACCOUNT_NOT_FOUND", fields.get("reason"));
            assertEquals(STUDENT, fields.get("studentId"));
        }
        verifyNoInteractions(reader);
    }

    @Test
    @DisplayName("La consulta deja su propia linea AUDIT_TRAIL_QUERY con el ADMIN, la cuenta y lo que pidio")
    void theQueryIsAuditedToo() {
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(ACCOUNT);
        when(accounts.findOptionalByKey(any())).thenReturn(Optional.of(account));
        when(reader.findAccountPage(any(), any(), any(), anyInt(), anyInt())).thenReturn(List.of());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.adminTrail(STUDENT, COURSE, new AuditTrailQuery(0, 20, null, null));

            Map<String, String> fields = AuditLogCapture.fields(audit.lines("AUDIT_TRAIL_QUERY").get(0));
            assertEquals("USER", fields.get("actorType"));
            assertEquals(ADMIN, fields.get("actor"));
            assertEquals("ADMIN", fields.get("role"));
            assertEquals(ACCOUNT.toString(), fields.get("accountId"));
            assertEquals("SUCCESS", fields.get("result"));
            assertEquals(STUDENT, fields.get("studentId"));
            assertEquals(COURSE, fields.get("courseId"));
            assertEquals("20", fields.get("size"));
        }
    }

    @Test
    @DisplayName("Pagina negativa, tamano fuera de 1..100 o ventana vacia son 400 INVALID_QUERY")
    void rejectsAnInvalidQuery() {
        ZonedDateTime instant = ZonedDateTime.parse("2026-10-01T00:00:00Z");

        assertThrows(InvalidAuditTrailQueryException.class, () -> new AuditTrailQuery(-1, 20, null, null));
        assertThrows(InvalidAuditTrailQueryException.class, () -> new AuditTrailQuery(0, 0, null, null));
        assertThrows(InvalidAuditTrailQueryException.class,
                () -> new AuditTrailQuery(0, AuditTrailQuery.MAX_PAGE_SIZE + 1, null, null));
        // B14: a page past any row is valid and reads as an empty page, as in every history.
        assertDoesNotThrow(() -> new AuditTrailQuery(Integer.MAX_VALUE, 2, null, null));
        assertThrows(InvalidAuditTrailQueryException.class, () -> new AuditTrailQuery(0, 20, instant, instant));
    }
}
