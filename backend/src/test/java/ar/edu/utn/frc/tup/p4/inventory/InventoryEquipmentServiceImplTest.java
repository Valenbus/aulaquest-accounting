package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResponse;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.RejectedItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.RejectedItemView;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InventoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryEquipmentServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryActor;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryIdentityPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryRole;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * La seleccion del propio alumno: el estudiante sale de la identidad, nunca de
 * la ruta, y cada pedido deja una linea de auditoria con los conteos.
 */
class InventoryEquipmentServiceImplTest {

    private static final String STUDENT = "00000000-0000-4000-8000-0000000000a1";
    private static final String COHORT = "cohort-1";
    private static final UUID ACCOUNT = UUID.randomUUID();

    private final InventoryIdentityPort identityPort = mock(InventoryIdentityPort.class);
    private final InventoryItemTransactionService transactions = mock(InventoryItemTransactionService.class);
    private final AuditLogger auditLogger = mock(AuditLogger.class);

    private final InventoryEquipmentServiceImpl service =
            new InventoryEquipmentServiceImpl(identityPort, transactions, auditLogger);

    @Test
    void theStudentComesFromTheIdentityAndTheRejectionIsMapped() {
        UUID equipped = UUID.randomUUID();
        UUID unequipped = UUID.randomUUID();
        UUID rejected = UUID.randomUUID();
        asStudent();
        when(transactions.replaceEquippedSelection(STUDENT, COHORT, practical(equipped, rejected)))
                .thenReturn(new EquipSelectionResult(ACCOUNT, practical(equipped), List.of(unequipped),
                        List.of(new RejectedItem(rejected, ItemRejectionReason.ITEM_NOT_AVAILABLE))));

        EquipSelectionResponse response = service.replaceMySelection(COHORT, practical(equipped, rejected));

        assertAll(
                () -> assertEquals(List.of(equipped), response.equipped()),
                () -> assertEquals(practical(equipped), response.items()),
                () -> assertEquals(List.of(unequipped), response.unequipped()),
                () -> assertEquals(List.of(RejectedItemView.of(rejected,
                        ItemRejectionReason.ITEM_NOT_AVAILABLE)), response.rejected()));
    }

    @Test
    void eachRequestLeavesOneAuditLineWithTheCounts() {
        UUID equipped = UUID.randomUUID();
        UUID alsoSelected = UUID.randomUUID();
        UUID unequipped = UUID.randomUUID();
        UUID rejected = UUID.randomUUID();
        asStudent();
        when(transactions.replaceEquippedSelection(STUDENT, COHORT, practical(equipped, alsoSelected, rejected)))
                .thenReturn(new EquipSelectionResult(ACCOUNT, practical(equipped, alsoSelected),
                        List.of(unequipped),
                        List.of(new RejectedItem(rejected, ItemRejectionReason.ITEM_NOT_AVAILABLE))));

        service.replaceMySelection(COHORT, practical(equipped, alsoSelected, rejected));

        ArgumentCaptor<AuditEvent> line = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditLogger).record(line.capture());
        AuditEvent event = line.getValue();
        assertAll(
                () -> assertEquals("ITEMS_EQUIPMENT_UPDATED", event.getAction()),
                () -> assertEquals(AuditResult.SUCCESS, event.getResult()),
                () -> assertEquals(ACCOUNT, event.getAccountId()),
                () -> assertEquals(STUDENT, event.getActor().id()),
                // Conteos, nunca la lista de ids: ninguno de los cuatro ids aparece en la linea.
                () -> assertEquals(3, event.getDetails().get("selected")),
                () -> assertEquals(2, event.getDetails().get("equipped")),
                () -> assertEquals(1, event.getDetails().get("unequipped")),
                () -> assertEquals(1, event.getDetails().get("rejected")),
                () -> assertEquals(COHORT, event.getDetails().get("courseId")),
                () -> assertFalse(event.getDetails().toString().contains(equipped.toString()),
                        "la linea de auditoria no lleva ids de instancias"));
    }

    @Test
    void anEmptySelectionIsAuditedAsZeroSelected() {
        asStudent();
        when(transactions.replaceEquippedSelection(STUDENT, COHORT, List.of()))
                .thenReturn(new EquipSelectionResult(ACCOUNT, List.of(), List.of(), List.of()));

        service.replaceMySelection(COHORT, List.of());

        ArgumentCaptor<AuditEvent> line = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditLogger).record(line.capture());
        assertEquals(0, line.getValue().getDetails().get("selected"));
    }

    @Test
    void aNullSelectionIsAuditedAsZeroSelectedAndNeverThrows() {
        asStudent();
        when(transactions.replaceEquippedSelection(STUDENT, COHORT, null))
                .thenReturn(new EquipSelectionResult(ACCOUNT, List.of(), List.of(), List.of()));

        EquipSelectionResponse response = service.replaceMySelection(COHORT, null);

        ArgumentCaptor<AuditEvent> line = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditLogger).record(line.capture());
        assertAll(
                () -> assertEquals(0, line.getValue().getDetails().get("selected")),
                () -> assertEquals(List.of(), response.equipped()));
    }

    @Test
    void aCallerWithoutIdentityIsDenied() {
        when(identityPort.currentActor()).thenReturn(Optional.empty());

        assertThrows(InventoryAccessDeniedException.class, () -> service.replaceMySelection(COHORT, List.of()));

        verifyNoInteractions(transactions, auditLogger);
    }

    @Test
    void anAdministratorDoesNotEquipForSomebodyElse() {
        when(identityPort.currentActor())
                .thenReturn(Optional.of(new InventoryActor(STUDENT, Set.of(InventoryRole.ADMIN))));

        assertThrows(InventoryAccessDeniedException.class, () -> service.replaceMySelection(COHORT, List.of()));

        verifyNoInteractions(transactions, auditLogger);
    }

    private static List<EquipSelectionItem> practical(UUID... ids) {
        return Arrays.stream(ids).map(id -> new EquipSelectionItem(id, EquipmentRow.PRACTICAL)).toList();
    }

    private void asStudent() {
        when(identityPort.currentActor())
                .thenReturn(Optional.of(new InventoryActor(STUDENT, Set.of(InventoryRole.ALUMNO))));
    }
}
