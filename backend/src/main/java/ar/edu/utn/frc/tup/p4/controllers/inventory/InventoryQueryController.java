package ar.edu.utn.frc.tup.p4.controllers.inventory;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemHistoryPageResponse;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The four inventory read routes. Person permissions are checked by the
 * authz-starter; a service call must also carry the account-read scope.
 * Ownership and organization live in the use case, which authorizes before
 * it reads. Both are gated behind {@code app.inventory.queries.enabled}.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.queries.enabled", havingValue = "true", matchIfMissing = false)
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/accounts",
        produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Inventory", description = "Item inventory of student accounts")
public class InventoryQueryController {

    /** Name of the cohort path variable. */
    private static final String COURSE_ID = "courseId";
    /** Name of the student path variable. */
    private static final String STUDENT_ID = "studentId";
    /** Name of the status filter of the inventory routes. */
    private static final String STATUS = "status";
    /** OpenAPI description of the status filter. */
    private static final String STATUS_DESCRIPTION = "AVAILABLE, EQUIPPED, RESERVED or CONSUMED; repeatable. "
            + "Absent lists every state but REVOKED";
    /**
     * Annotation attributes need a literal. It must equal the service's
     * DEFAULT_PAGE_SIZE, which a test checks.
     */
    private static final String DEFAULT_PAGE_SIZE = "20";

    /** Inventory use cases. */
    private final InventoryQueryService inventory;

    /**
     * Returns the authenticated student's own items, in any state or in the
     * states asked for.
     * @param courseId external cohort identifier
     * @param status states to list; absent lists every state but REVOKED
     * @return the items, newest first; empty when there are none
     */
    @GetMapping("/me/items")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.INVENTORY_SELF_READ, legacyRoles = "STUDENT")
    @Operation(summary = "Own inventory",
            description = "Items of the authenticated student in this cohort, in any state but REVOKED, or only "
                    + "in the states of status. The student is taken from the platform identity, never from a "
                    + "parameter.")
    public InventoryResponse myItems(@PathVariable(COURSE_ID) String courseId,
                                     @RequestParam(name = STATUS, required = false)
                                     @Parameter(description = STATUS_DESCRIPTION) List<String> status) {
        return inventory.getMyInventory(courseId, status);
    }

    /**
     * Returns one student's items, in any state or in the states asked for.
     * Administrators only.
     * @param courseId external cohort identifier
     * @param studentId external student identifier
     * @param status states to list; absent lists every state but REVOKED
     * @return the items, newest first; empty when there are none
     */
    @GetMapping("/{studentId}/items")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.INVENTORY_READ, legacyRoles = "ADMIN")
    @Operation(summary = "Inventory of a student (ADMIN)",
            description = "Items of one student in this cohort, in any state but REVOKED, or only in the states "
                    + "of status.")
    public InventoryResponse items(@PathVariable(COURSE_ID) String courseId,
                                   @PathVariable(STUDENT_ID) String studentId,
                                   @RequestParam(name = STATUS, required = false)
                                   @Parameter(description = STATUS_DESCRIPTION) List<String> status) {
        return inventory.getInventory(studentId, courseId, status);
    }

    /**
     * Returns one page of a student's item history. Administrators only.
     * @param courseId external cohort identifier
     * @param studentId external student identifier
     * @param page zero-based page number
     * @param size page size, up to {@link InventoryQueryService#MAX_PAGE_SIZE}
     * @return the page, newest first
     */
    @GetMapping("/{studentId}/items-history")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.INVENTORY_READ, legacyRoles = "ADMIN")
    @Operation(summary = "Item history of a student (ADMIN)",
            description = "Every item instance of the student, in any state, with its purchase order "
                    + "and the challenge that consumed it. Paged, newest first.")
    public ItemHistoryPageResponse itemsHistory(
            @PathVariable(COURSE_ID) String courseId,
            @PathVariable(STUDENT_ID) String studentId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page number") int page,
            @RequestParam(defaultValue = DEFAULT_PAGE_SIZE)
            @Parameter(description = "Page size, from 1 up to " + InventoryQueryService.MAX_PAGE_SIZE) int size) {
        return inventory.getItemHistory(studentId, courseId, page, size);
    }

    /**
     * Returns the lives and items of a student, for Roadmap.
     * @param courseId external cohort identifier
     * @param studentId external student identifier
     * @return current and reserved lives plus the items in any state
     */
    @GetMapping("/{studentId}/equip-summary")
    @PreAuthorize("(" + ServiceScopes.SERVICE_WITH_ACCOUNT_READ + ") or " + AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.INVENTORY_SUMMARY_READ, legacyRoles = {"ADMIN", "STUDENT"},
            serviceScopes = ServiceScopes.ACCOUNT_READ)
    @Operation(summary = "Equipment summary of a student",
            description = "Lives and items for Roadmap. An internal service with the account read scope or an "
                    + "administrator may ask for any student; a student only for their own account.")
    public EquipSummaryResponse equipSummary(@PathVariable(COURSE_ID) String courseId,
                                             @PathVariable(STUDENT_ID) String studentId) {
        return inventory.getEquipSummary(studentId, courseId);
    }
}
