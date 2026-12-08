package ar.edu.utn.frc.tup.p4.controllers.accounts;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CoinsAmountFilter;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyWindow;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.OwnMovementsFilter;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.StudentEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentEconomyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.ZonedDateTime;

/**
 * The wallet of the authenticated student, paged by the server (docs/plan-paginacion-servidor.md,
 * P4): one list of the coins, lives and item movements and the totals of a period, so the front
 * stops reading every page of the three histories. The student comes from the platform identity,
 * never from a parameter. Same flag as the own account query.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "queries-enabled", havingValue = "true")
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/accounts/me",
        produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Student Wallet", description = "Movements and totals of the authenticated student, paged by the server")
public class StudentEconomyController {
    private static final String FROM = "Inclusive window lower bound, ISO-8601 with zone";
    private static final String TO = "Exclusive window upper bound, ISO-8601 with zone";
    private static final String COURSE = "External cohort identifier";

    /** Wallet use cases. */
    private final StudentEconomyService wallet;

    /**
     * Own movements of the three ledgers, one page.
     * @param courseId external cohort identifier
     * @param page zero-based page number
     * @param size page size
     * @param from inclusive window lower bound
     * @param to exclusive window upper bound
     * @param filter optional ledgers, types, coins filters and grouping
     * @return one page of the own movements
     */
    @Operation(
            summary = "Own movements of coins, lives and items",
            description = "The coins and lives entries and the item movements of the authenticated student in this "
                    + "cohort, newest first, with the filters and the grouping of the cohort movements: "
                    + "group=transaction pages by whole transactions, match=any combines resource and "
                    + "movement_type with OR, and direction, min_amount and max_amount compare the coins amount "
                    + "(of the entry, or the net of the transaction). Each row is the one the own histories show: "
                    + "requested_by and requested_by_role are null and a reversal comes without its free reason.")
    @GetMapping("/movements")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COINS_SELF_READ, legacyRoles = "STUDENT")
    public CourseMovementsPage myMovements(
            @PathVariable @Parameter(description = COURSE) String courseId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page number") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size up to "
                    + LedgerHistoryQuery.MAX_PAGE_SIZE) int size,
            @RequestParam(required = false) @Parameter(description = FROM)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = TO)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to,
            @ParameterObject OwnMovementsFilter filter) {
        CourseMovementsQuery query = CourseMovementsQuery.of(page, size, from, to, filter.resource(),
                        filter.movementType(), null)
                .groupedBy(filter.group())
                .matching(filter.match())
                .withCoins(CoinsAmountFilter.of(filter.direction(), filter.minAmount(), filter.maxAmount()));
        return wallet.myMovements(courseId, query);
    }

    /**
     * Own totals of a period.
     * @param courseId external cohort identifier
     * @param from inclusive window lower bound of the ledger values
     * @param to exclusive window upper bound of the ledger values
     * @return the totals
     */
    @Operation(
            summary = "Own economy summary",
            description = "Coins earned and spent and lives lost by the authenticated student inside the window "
                    + "(open when absent), plus the balances and lives now. Same sums as the cohort summary: a "
                    + "reversal counts on the side of the entry it reverses.")
    @GetMapping("/economy-summary")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COINS_SELF_READ, legacyRoles = "STUDENT")
    public StudentEconomySummaryResponse mySummary(
            @PathVariable @Parameter(description = COURSE) String courseId,
            @RequestParam(required = false) @Parameter(description = FROM)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = TO)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to) {
        return wallet.mySummary(courseId, EconomyWindow.of(from, to));
    }
}
