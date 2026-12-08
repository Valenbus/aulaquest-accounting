package ar.edu.utn.frc.tup.p4.controllers.accounts;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyWindow;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.PlatformEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.services.accounts.CourseEconomyService;
import ar.edu.utn.frc.tup.p4.shared.AnalyticRead;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.ZonedDateTime;

/**
 * Economy of every cohort of the caller organization for the global dashboard (tpi-accounting#374),
 * aggregates only. Same flag as the cohort economy; accounting.economy.read, legacy role ADMIN only,
 * because a total of every cohort has no cohort a PROFESSOR or GESTOR could be assigned to. The
 * organization is the one the Gateway sends: there is no platform-wide total.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "queries-enabled", havingValue = "true")
@RequestMapping(value = "${app.api.private-path}/economy", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Platform Economy",
        description = "Aggregated coins and lives of every cohort of the organization, for the dashboard")
public class PlatformEconomyController {

    /** Economy use cases. */
    private final CourseEconomyService economy;

    /**
     * Totals of every cohort.
     * @param from inclusive window lower bound of the ledger values
     * @param to exclusive window upper bound of the ledger values
     * @return the summary
     */
    @Operation(
            summary = "Economy summary of the organization",
            description = "Same values as the cohort summary, added over every cohort of the caller "
                    + "organization, plus how many of its cohorts have accounts. Each total is "
                    + "the exact sum of the cohort summaries; the averages use "
                    + "every active account. No student or cohort identity.")
    @GetMapping("/summary")
    @AnalyticRead
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.ECONOMY_READ, legacyRoles = "ADMIN")
    public PlatformEconomySummaryResponse summary(
            @RequestParam(required = false) @Parameter(description = "Inclusive window lower bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = "Exclusive window upper bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to) {
        return economy.platformSummary(EconomyWindow.of(from, to));
    }
}
