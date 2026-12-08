package ar.edu.utn.frc.tup.p4.controllers;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsHistoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.ZonedDateTime;

/**
 * Coins movement history per student and cohort, under the private path.
 * Gated by {@code app.coins.history.enabled} like its services, so the app
 * boots without a real {@code CoinsAccountPort} until Persona 1 lands.
 */
@RestController
@RequestMapping("${app.api.private-path}/courses/{courseId}/accounts")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.history.enabled", havingValue = "true", matchIfMissing = false)
@Tag(name = "Coins History", description = "Immutable coins movement history of student accounts")
@SuppressWarnings("PMD.CommentSize") // file-wide in PMD 7: both endpoints' @param tags exceed 6 lines
public class CoinsHistoryController {

    /** History use case that resolves identity, authorization and paging. */
    private final CoinsHistoryService coinsHistoryService;

    /**
     * Pages the authenticated student's own movements in this cohort.
     * @param courseId external cohort identifier
     * @param page zero-based page number
     * @param size page size, bounded by the module maximum
     * @param from inclusive window lower bound, ISO-8601 with zone
     * @param to exclusive window upper bound, ISO-8601 with zone
     * @return one page of movements, newest first
     */
    @Operation(
            summary = "Own coins movement history",
            description = "Movement history of the authenticated student in this cohort. "
                    + "An account without history is an empty page; without an account yet it is a 404 "
                    + "ACCOUNTING_ACCOUNT_PROVISIONING, like GET /me.")
    @GetMapping("/me/coins-movements")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COINS_SELF_READ, legacyRoles = "STUDENT")
    public LedgerHistoryPage ownHistory(
            @PathVariable @Parameter(description = "External cohort identifier") String courseId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page number") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size up to "
                    + LedgerHistoryQuery.MAX_PAGE_SIZE) int size,
            @RequestParam(required = false) @Parameter(description = "Inclusive window lower bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = "Exclusive window upper bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to) {
        return coinsHistoryService.currentStudentHistory(courseId, query(page, size, from, to));
    }

    /**
     * Pages one explicit student's movements in this cohort, ADMIN only.
     * @param courseId external cohort identifier
     * @param studentId exact external student identifier
     * @param page zero-based page number
     * @param size page size, bounded by the module maximum
     * @param from inclusive window lower bound, ISO-8601 with zone
     * @param to exclusive window upper bound, ISO-8601 with zone
     * @return one page of movements, newest first
     */
    @Operation(
            summary = "Explicit student coins movement history",
            description = "Movement history of one student in this cohort, restricted to ADMIN. "
                    + "An account without history is an empty page; a student without an account is a 404 "
                    + "ACCOUNTING_ACCOUNT_NOT_FOUND.")
    @GetMapping("/{studentId}/coins-movements")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COINS_READ, legacyRoles = "ADMIN")
    public LedgerHistoryPage explicitHistory(
            @PathVariable @Parameter(description = "External cohort identifier") String courseId,
            @PathVariable @Parameter(description = "Exact external student identifier") String studentId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page number") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size up to "
                    + LedgerHistoryQuery.MAX_PAGE_SIZE) int size,
            @RequestParam(required = false) @Parameter(description = "Inclusive window lower bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = "Exclusive window upper bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to) {
        return coinsHistoryService.adminHistory(studentId, courseId, query(page, size, from, to));
    }

    private LedgerHistoryQuery query(int page, int size, ZonedDateTime from, ZonedDateTime to) {
        Instant fromInstant = from == null ? null : from.toInstant();
        Instant toInstant = to == null ? null : to.toInstant();
        return new LedgerHistoryQuery(page, size, fromInstant, toInstant);
    }
}
