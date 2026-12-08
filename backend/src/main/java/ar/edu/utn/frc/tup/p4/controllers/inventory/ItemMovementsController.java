package ar.edu.utn.frc.tup.p4.controllers.inventory;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementsPageResponse;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemMovementsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.ZonedDateTime;

/**
 * Item movement history (the item ledger), with the same shape as the coins
 * and lives histories. Gated behind {@code app.inventory.queries.enabled},
 * like its use case and the other inventory reads. Person permissions are
 * checked by the authz-starter; ownership lives in the use case.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.queries.enabled", havingValue = "true", matchIfMissing = false)
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/accounts",
        produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Item Movements", description = "Item ledger of student accounts")
@SuppressWarnings("PMD.CommentSize") // Checkstyle requires one @param per argument: the javadoc exceeds 6 lines
public class ItemMovementsController {

    /** Name of the cohort path variable. */
    private static final String COURSE_ID = "courseId";
    /** Literal for the annotations; equal to InventoryQueryService.DEFAULT_PAGE_SIZE. */
    private static final String DEFAULT_PAGE_SIZE = "20";
    /** Description of the from parameter. */
    private static final String FROM = "Inclusive window lower bound, ISO-8601 with zone";
    /** Description of the to parameter. */
    private static final String TO = "Exclusive window upper bound, ISO-8601 with zone";
    /** Description of the size parameter. */
    private static final String SIZE = "Page size, from 1 up to " + InventoryQueryService.MAX_PAGE_SIZE;

    /** History use case. */
    private final ItemMovementsService movements;

    /**
     * Returns one page of the authenticated student's item movements.
     * @param courseId external cohort identifier
     * @param page zero-based page number
     * @param size page size
     * @param from inclusive window lower bound
     * @param to exclusive window upper bound
     * @return the page, newest first
     */
    @GetMapping("/me/items-movements")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.INVENTORY_SELF_READ, legacyRoles = "STUDENT")
    @Operation(summary = "Own item movement history",
            description = "Item ledger of the authenticated student in this cohort: purchases, spent and "
                    + "returned charges, and revocations. Paged, newest first. An account without movements "
                    + "is an empty page; without an account yet it is a 404 ACCOUNTING_ACCOUNT_PROVISIONING, "
                    + "like GET /me.")
    public ItemMovementsPageResponse myItemMovements(
            @PathVariable(COURSE_ID) String courseId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page number") int page,
            @RequestParam(defaultValue = DEFAULT_PAGE_SIZE) @Parameter(description = SIZE) int size,
            @RequestParam(required = false) @Parameter(description = FROM)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = TO)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to) {
        return movements.getMyItemMovements(courseId, page, size, instant(from), instant(to));
    }

    /**
     * Returns one page of a student's item movements. Administrators only.
     * @param courseId external cohort identifier
     * @param studentId external student identifier
     * @param page zero-based page number
     * @param size page size
     * @param from inclusive window lower bound
     * @param to exclusive window upper bound
     * @return the page, newest first
     */
    @GetMapping("/{studentId}/items-movements")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.INVENTORY_READ, legacyRoles = "ADMIN")
    @Operation(summary = "Item movement history of a student (ADMIN)",
            description = "Item ledger of one student in this cohort: purchases, spent and returned charges, "
                    + "and revocations. Paged, newest first.")
    public ItemMovementsPageResponse itemMovements(
            @PathVariable(COURSE_ID) String courseId,
            @PathVariable("studentId") String studentId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page number") int page,
            @RequestParam(defaultValue = DEFAULT_PAGE_SIZE) @Parameter(description = SIZE) int size,
            @RequestParam(required = false) @Parameter(description = FROM)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = TO)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to) {
        return movements.getItemMovements(studentId, courseId, page, size, instant(from), instant(to));
    }

    private static Instant instant(ZonedDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
