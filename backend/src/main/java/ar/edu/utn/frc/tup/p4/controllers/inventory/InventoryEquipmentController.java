package ar.edu.utn.frc.tup.p4.controllers.inventory;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionRequest;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResponse;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEquipmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The student's own equipment selection. Replaces the equipped set with what
 * the body carries, so one call equips and unequips; the student comes from
 * the platform identity, never from the route. Roadmap left this flow on
 * 2026-09-30 and its Kafka command stays as an alternative path.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.equipment.enabled", havingValue = "true", matchIfMissing = false)
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/accounts/me/items",
        produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Inventory", description = "Item inventory of student accounts")
public class InventoryEquipmentController {

    /** Equipment use case. */
    private final InventoryEquipmentService equipment;

    /**
     * Replaces the equipped items of the authenticated student in this cohort.
     * @param courseId external cohort identifier
     * @param request the whole selection; an empty list unequips everything
     * @return the resulting set, what was unequipped and what was rejected
     */
    @PutMapping(value = "/equipped", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.INVENTORY_WRITE, legacyRoles = "STUDENT")
    @Operation(summary = "Confirm the equipment selection",
            description = "The body is the complete selection, each item with its row: what is listed ends "
                    + "up EQUIPPED in that row and what is equipped and not listed is unequipped. The row "
                    + "decides which challenges reserve the item: PRACTICAL only practical ones, THEORETICAL "
                    + "only theoretical ones, ALL_CHALLENGES both (only items of scope ALL); an exam "
                    + "reserves only the items with usable_in_exams. A row that does not admit the item's "
                    + "scope, a duplicate effect in the same row, a consumed item, or a reserved "
                    + "item in another row comes back inside 'rejected' with a stable code. A reserved item "
                    + "listed in its own row stays as it is. "
                    + "Repeating the same request changes nothing.")
    public EquipSelectionResponse replaceSelection(@PathVariable("courseId") String courseId,
                                                   @Valid @RequestBody EquipSelectionRequest request) {
        return equipment.replaceMySelection(courseId, request.items());
    }
}
