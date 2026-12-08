package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesHistoryPage;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesHistoryQuery;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesLedgerEntryView;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesHistoryServiceImpl;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * B9 de la auditoria del 2026-11-04, en vidas: el motivo de un LIFE_REVERSAL es el
 * texto libre del profesor o del ADMIN (CHALLENGE_REVERSED) y puede traer datos
 * personales. El alumno no lo ve en /me; la ruta ADMIN lo trae completo.
 */
@ExtendWith(MockitoExtension.class)
class LivesHistoryServiceImplTest {

    private static final String COHORT = "course-42";
    private static final String STUDENT = "3f1c2b7a-9d4e-4c61-8a2b-5e6f7a8b9c0d";
    private static final String ADMIN = "7b2e4c1a-0d3f-4a5b-9c8d-1e2f3a4b5c6d";
    private static final UUID ACCOUNT = UUID.fromString("6a4f2127-4dc1-4f8d-b2a6-3f0ff3a5d1a2");
    private static final String REASON = "Error de carga, alumno Juan Perez";
    private static final LivesHistoryQuery QUERY = new LivesHistoryQuery(0, 20, null, null);

    @Mock
    private AccountIdentityProvider identityProvider;
    @Mock
    private AccountAccessService accountAccessService;
    @Mock
    private LivesLedgerRepository ledgerRepository;
    @Spy
    private AuditLogger auditLogger = new AuditLogger();
    @InjectMocks
    private LivesHistoryServiceImpl service;

    @BeforeEach
    void accountWithAReversalAndALoss() {
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(ACCOUNT);
        when(accountAccessService.findOptionalByKey(new AccountKey(STUDENT, COHORT))).thenReturn(Optional.of(account));
        when(ledgerRepository.findAccountPage(ACCOUNT, null, null, 0, 20)).thenReturn(List.of(reversal(), loss()));
        when(ledgerRepository.countAccountEntries(ACCOUNT, null, null)).thenReturn(2L);
    }

    @Test
    void ownHistoryHidesTheReasonOfAReversalAndKeepsTheRest() {
        when(identityProvider.currentActor()).thenReturn(new AuthenticatedActor(STUDENT, Set.of("ALUMNO")));

        LivesHistoryPage page = service.currentStudentHistory(COHORT, QUERY);

        LivesLedgerEntryView reversal = page.content().get(0);
        assertNull(reversal.description());
        assertEquals(LifeMovementType.LIFE_REVERSAL, reversal.movementType());
        assertEquals(1, reversal.quantity());
        assertEquals("att-1", reversal.sourceReferenceId());
        assertEquals("nota del asiento", page.content().get(1).description());
        assertEquals(2L, page.totalElements());
    }

    @Test
    void adminHistoryKeepsTheReasonOfAReversal() {
        when(identityProvider.currentActor()).thenReturn(new AuthenticatedActor(ADMIN, Set.of("ADMIN")));

        LivesHistoryPage page = service.adminHistory(STUDENT, COHORT, QUERY);

        assertEquals(REASON, page.content().get(0).description());
    }

    private static LivesLedgerEntryView reversal() {
        return new LivesLedgerEntryView(UUID.randomUUID(), 1, 3, LifeMovementType.LIFE_REVERSAL, "att-1", REASON,
                ZonedDateTime.parse("2026-09-02T10:00:00Z"), UUID.randomUUID(), null);
    }

    private static LivesLedgerEntryView loss() {
        return new LivesLedgerEntryView(UUID.randomUUID(), -1, 2, LifeMovementType.CHALLENGE_DEDUCT, "att-1",
                "nota del asiento", ZonedDateTime.parse("2026-09-01T10:00:00Z"), null, null);
    }
}
