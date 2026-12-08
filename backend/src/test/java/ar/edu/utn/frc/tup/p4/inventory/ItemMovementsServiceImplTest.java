package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementsPageResponse;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InvalidInventoryQueryException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InventoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.ItemMovementsServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryActor;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryIdentityPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryRole;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Item movement history: what each caller gets, and that nothing is read without an identified caller. */
class ItemMovementsServiceImplTest {

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final String STUDENT = "student-1";
    private static final String OTHER_STUDENT = "student-2";
    private static final String COURSE = "course-1";
    private static final Instant CREATED = Instant.parse("2026-09-10T09:00:00Z");

    private final InventoryItemRepository repository = mock(InventoryItemRepository.class);
    private final InventoryAccountPort accountPort = mock(InventoryAccountPort.class);
    private final InventoryIdentityPort identityPort = mock(InventoryIdentityPort.class);
    private final ItemMovementsServiceImpl service =
            new ItemMovementsServiceImpl(repository, accountPort, identityPort, new AuditLogger());

    @Test
    void myMovementsReadTheAuthenticatedStudentsAccount() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        accountExists(STUDENT);
        when(repository.countMovements(ACCOUNT, null, null)).thenReturn(21L);
        when(repository.findMovements(ACCOUNT, null, null, 1, 20)).thenReturn(List.of(movement()));

        ItemMovementsPageResponse page = service.getMyItemMovements(COURSE, 1, 20, null, null);

        assertEquals(1, page.content().size());
        assertEquals(21L, page.totalElements());
        assertEquals(2, page.totalPages());
        verify(accountPort).findOptionalByKey(STUDENT, COURSE);
    }

    @Test
    void myMovementsWithoutAnAccountYetAreTheProvisioningError() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        when(accountPort.findOptionalByKey(STUDENT, COURSE)).thenReturn(Optional.empty());

        assertThrows(AccountNotYetProvisionedException.class,
                () -> service.getMyItemMovements(COURSE, 0, 20, null, null));
        verifyNoInteractions(repository);
    }

    @Test
    void aPageBeyondTheLastIsEmptyWithoutReadingRows() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        accountExists(STUDENT);
        when(repository.countMovements(ACCOUNT, null, null)).thenReturn(3L);

        assertTrue(service.getMyItemMovements(COURSE, 1, 20, null, null).content().isEmpty());
        verify(repository, never()).findMovements(any(), any(), any(), anyInt(), anyInt());
    }

    @Test
    void anInvalidPageOrWindowIsRejectedBeforeAnyRead() {
        actsAs(STUDENT, InventoryRole.ALUMNO);

        assertThrows(InvalidInventoryQueryException.class,
                () -> service.getMyItemMovements(COURSE, 0, 20, CREATED, CREATED));
        assertThrows(InvalidInventoryQueryException.class,
                () -> service.getMyItemMovements(COURSE, -1, 20, null, null));
        assertThrows(InvalidInventoryQueryException.class,
                () -> service.getMyItemMovements(COURSE, 0, 101, null, null));
        verifyNoInteractions(accountPort, repository);
    }

    @Test
    void withoutAnIdentifiedCallerNothingIsRead() {
        when(identityPort.currentActor()).thenReturn(Optional.empty());

        assertThrows(InventoryAccessDeniedException.class,
                () -> service.getMyItemMovements(COURSE, 0, 20, null, null));
        assertThrows(InventoryAccessDeniedException.class,
                () -> service.getItemMovements(OTHER_STUDENT, COURSE, 0, 20, null, null));
        verifyNoInteractions(accountPort, repository);
    }

    @Test
    void theAdministratorReadsAnotherStudentsMovementsAndIsAudited() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(OTHER_STUDENT);
        when(repository.countMovements(ACCOUNT, null, null)).thenReturn(1L);
        when(repository.findMovements(ACCOUNT, null, null, 0, 20)).thenReturn(List.of(movement()));

        List<String> lines;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            service.getItemMovements(OTHER_STUDENT, COURSE, 0, 20, null, null);
            lines = captured.lines("ITEMS_MOVEMENTS_QUERY");
        }

        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("SUCCESS"));
    }

    @Test
    void anAdministratorAskingForAMissingAccountIsRejectedAndAudited() {
        actsAs("admin-1", InventoryRole.ADMIN);
        when(accountPort.findOptionalByKey(OTHER_STUDENT, COURSE)).thenReturn(Optional.empty());

        List<String> lines;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            assertThrows(AccountNotFoundException.class,
                    () -> service.getItemMovements(OTHER_STUDENT, COURSE, 0, 20, null, null));
            lines = captured.lines("ITEMS_MOVEMENTS_QUERY");
        }

        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("ACCOUNT_NOT_FOUND"));
    }

    private void actsAs(String subjectId, InventoryRole... roles) {
        when(identityPort.currentActor()).thenReturn(Optional.of(new InventoryActor(subjectId, Set.of(roles))));
    }

    private void accountExists(String studentId) {
        when(accountPort.findOptionalByKey(studentId, COURSE)).thenReturn(Optional.of(
                new InventoryAccountHandleStub(ACCOUNT, studentId, COURSE, true, 3, 0, BigDecimal.ZERO,
                        BigDecimal.ZERO)));
    }

    private static ItemMovementEntryResponse movement() {
        return new ItemMovementEntryResponse(UUID.randomUUID(), UUID.randomUUID(), "Escudo", "SHIELD",
                ItemTransitionType.ACQUIRED, 1, 1, null, "ord-1", CREATED);
    }
}
