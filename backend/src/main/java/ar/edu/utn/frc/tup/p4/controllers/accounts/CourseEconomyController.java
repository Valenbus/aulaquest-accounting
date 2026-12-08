package ar.edu.utn.frc.tup.p4.controllers.accounts;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CoinsAmountFilter;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseEconomyTimelineResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsFilter;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyGranularity;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyWindow;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.StudentEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.services.accounts.CourseEconomyService;
import ar.edu.utn.frc.tup.p4.shared.AnalyticRead;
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
 * Economy dashboard of a cohort (tpi-accounting#373): the aggregates and the movements of every
 * account, read only. Same flag and legacy roles as the staff account query, behind
 * accounting.cohort-economy.read; the cohort assignment, or for an ADMIN the cohort being of the
 * caller organization, is checked in the application service.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "queries-enabled", havingValue = "true")
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/economy",
        produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Course Economy", description = "Coins, lives and items of a cohort, for the teacher dashboard")
public class CourseEconomyController {
    private static final String FROM = "Inclusive window lower bound, ISO-8601 with zone";
    private static final String TO = "Exclusive window upper bound, ISO-8601 with zone";
    private static final String COURSE = "External cohort identifier";

    /** Economy use cases. */
    private final CourseEconomyService economy;

    /**
     * Totals of the cohort.
     * @param courseId external cohort identifier
     * @param from inclusive window lower bound of the ledger values
     * @param to exclusive window upper bound of the ledger values
     * @return the summary
     */
    @Operation(
            summary = "Economy summary of a cohort",
            description = "Coins earned and spent and lives lost (from the ledgers, inside the window), plus "
                    + "balances and lives now. Reserved coins are not spent. Averages use active accounts only. "
                    + "items counts the item instances of the active accounts by their state now: the window "
                    + "does not apply to it.")
    @GetMapping("/summary")
    @AnalyticRead
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COHORT_ECONOMY_READ, legacyRoles = {PlatformRoles.ADMIN,
            PlatformRoles.PROFESSOR, PlatformRoles.GESTOR})
    public CourseEconomySummaryResponse summary(
            @PathVariable @Parameter(description = COURSE) String courseId,
            @RequestParam(required = false) @Parameter(description = FROM)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = TO)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to) {
        return economy.summary(courseId, EconomyWindow.of(from, to));
    }

    /**
     * Totals of one student of the cohort, so the staff panel pages the movements.
     * @param courseId external cohort identifier
     * @param studentId external student identifier
     * @param from inclusive window lower bound of the ledger values
     * @param to exclusive window upper bound of the ledger values
     * @return the totals of the student
     */
    @Operation(
            summary = "Economy summary of one student of a cohort",
            description = "Coins earned and spent and lives lost by the student (from the ledgers, inside the "
                    + "window; open when absent), plus the balances and lives of the account now. Same sums as the "
                    + "cohort summary: a reversal counts on the side of the entry it reverses. Same access as the "
                    + "movements of the cohort. A student without an account in the cohort answers 404.")
    @GetMapping("/students/{studentId}/summary")
    @AnalyticRead
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COHORT_ECONOMY_READ, legacyRoles = {PlatformRoles.ADMIN,
            PlatformRoles.PROFESSOR, PlatformRoles.GESTOR})
    public StudentEconomySummaryResponse studentSummary(
            @PathVariable @Parameter(description = COURSE) String courseId,
            @PathVariable @Parameter(description = "External student identifier") String studentId,
            @RequestParam(required = false) @Parameter(description = FROM)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = TO)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to) {
        return economy.studentSummary(courseId, studentId, EconomyWindow.of(from, to));
    }

    /**
     * Ledger movements of the cohort per period.
     * @param courseId external cohort identifier
     * @param granularity day, week (default, ISO) or month
     * @param from inclusive window lower bound
     * @param to exclusive window upper bound
     * @return the timeline, oldest period first
     */
    @Operation(
            summary = "Economy timeline of a cohort",
            description = "Coins earned and spent and lives lost per day, ISO week or month, oldest first.")
    @GetMapping("/timeline")
    @AnalyticRead
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COHORT_ECONOMY_READ, legacyRoles = {PlatformRoles.ADMIN,
            PlatformRoles.PROFESSOR, PlatformRoles.GESTOR})
    public CourseEconomyTimelineResponse timeline(
            @PathVariable @Parameter(description = COURSE) String courseId,
            @RequestParam(required = false) @Parameter(description = "day, week or month; week by default")
            String granularity,
            @RequestParam(required = false) @Parameter(description = FROM)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = TO)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to) {
        return economy.timeline(courseId, EconomyGranularity.parse(granularity), EconomyWindow.of(from, to));
    }

    /**
     * Movements of every account of the cohort, newest first.
     * @param courseId external cohort identifier
     * @param page zero-based page number
     * @param size page size
     * @param from inclusive window lower bound
     * @param to exclusive window upper bound
     * @param filter optional ledgers, movement types and students
     * @param group {@code transaction} to page by whole transactions; by entry when absent
     * @return one page of movements
     */
    @Operation(
            summary = "Movements of a cohort",
            description = "Coins and lives entries and item movements of every account of the cohort, newest first, "
                    + "ties broken by id. Each row names its student and carries the same entry the history of "
                    + "that student returns (coins, lives or item, by resource); requested_by_role is set only "
                    + "on a reversal or a manual grant, and requested_by only on a manual grant. The items are "
                    + "those of the student item history: purchases, spent and returned charges and revocations. "
                    + "Filters add up; each one is optional and repeatable. requested_by keeps the entries a "
                    + "person performed, so it never matches an item movement. "
                    + "Every row carries transaction_ref: the transaction of the entry within its student (phase "
                    + "order, attempt, fix or undo, the order or attempt and, for a fix, its revision), null for "
                    + "an entry that joins nothing. With group=transaction the page holds whole transactions: page, "
                    + "size, total_elements and total_pages count transactions, a transaction is listed when any "
                    + "of its entries matches the filters and is dated by its first entry, which the window "
                    + "applies to, and its entries come together, newest first. match=any combines resource and "
                    + "movement_type with OR. direction, min_amount and max_amount compare the coins amount: of the "
                    + "entry, or the net coins of the transaction with group=transaction; a movement without coins "
                    + "never matches them.")
    @GetMapping("/movements")
    @AnalyticRead
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COHORT_ECONOMY_READ, legacyRoles = {PlatformRoles.ADMIN,
            PlatformRoles.PROFESSOR, PlatformRoles.GESTOR})
    public CourseMovementsPage movements(
            @PathVariable @Parameter(description = COURSE) String courseId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page number") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size up to "
                    + LedgerHistoryQuery.MAX_PAGE_SIZE) int size,
            @RequestParam(required = false) @Parameter(description = FROM)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = TO)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to,
            @ParameterObject CourseMovementsFilter filter,
            @RequestParam(required = false) @Parameter(description = "transaction to page by whole transactions;"
                    + " by entry when absent") String group) {
        return economy.movements(courseId, CourseMovementsQuery.of(page, size, from, to, filter.resource(),
                filter.movementType(), filter.studentId()).performedBy(filter.requestedBy()).groupedBy(group)
                .matching(filter.match())
                .withCoins(CoinsAmountFilter.of(filter.direction(), filter.minAmount(), filter.maxAmount())));
    }
}
