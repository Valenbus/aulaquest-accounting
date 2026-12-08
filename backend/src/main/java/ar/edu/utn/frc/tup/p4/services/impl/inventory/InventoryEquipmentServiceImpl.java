package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.RejectedItemView;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InventoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEquipmentService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryActor;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryIdentityPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryRole;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * The student's own equipment selection. The student is always the verified
 * identity, never a parameter, so there is no account to authorize beyond the
 * role. It opens no transaction: the one of the transition service is the
 * boundary, and the audit line is written once that one committed.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.equipment.enabled", havingValue = "true", matchIfMissing = false)
public class InventoryEquipmentServiceImpl implements InventoryEquipmentService {

    /** Verified identity built from the gateway headers. */
    private final InventoryIdentityPort identityPort;
    /** Equip and unequip transitions, with the lock and the transaction. */
    private final InventoryItemTransactionService transactions;
    /** The only writer of the accounting.audit line. */
    private final AuditLogger auditLogger;

    /** {@inheritDoc} */
    @Override
    public EquipSelectionResponse replaceMySelection(String courseCohortId, List<EquipSelectionItem> selection) {
        InventoryActor actor = identityPort.currentActor().orElseThrow(InventoryAccessDeniedException::new);
        if (!actor.hasRole(InventoryRole.ALUMNO)) {
            throw new InventoryAccessDeniedException();
        }
        EquipSelectionResult result =
                transactions.replaceEquippedSelection(actor.subjectId(), courseCohortId, selection);
        auditLogger.record(AuditEvent.of("ITEMS_EQUIPMENT_UPDATED",
                        AuditActor.user(actor.subjectId(), InventoryRole.ALUMNO.name()), AuditResult.SUCCESS)
                .accountId(result.accountId())
                .detail("courseId", courseCohortId)
                .detail("selected", selection == null ? 0 : selection.size())
                .detail("equipped", result.equipped().size())
                .detail("unequipped", result.unequipped().size())
                .detail("rejected", result.rejected().size())
                .build());
        List<RejectedItemView> rejected = result.rejected().stream()
                .map(item -> RejectedItemView.of(item.itemInstanceId(), item.reason()))
                .toList();
        List<UUID> equipped = result.equipped().stream().map(EquipSelectionItem::itemInstanceId).toList();
        return new EquipSelectionResponse(equipped, result.equipped(), result.unequipped(), rejected);
    }
}
