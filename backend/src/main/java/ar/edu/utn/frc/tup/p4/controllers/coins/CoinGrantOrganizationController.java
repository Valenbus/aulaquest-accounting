package ar.edu.utn.frc.tup.p4.controllers.coins;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesFilter;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesQuery;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOrganizationPolicyResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantOrganizationService;
import ar.edu.utn.frc.tup.p4.shared.AnalyticRead;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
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
 * Manual grants seen from the whole organization, for its admin. Same flag as the grants
 * themselves. Every grant is of one cohort: these routes only read.
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.grant.enabled", havingValue = "true")
@RequestMapping(value = "${app.api.private-path}/coin-grants", produces = MediaType.APPLICATION_JSON_VALUE)
public class CoinGrantOrganizationController {

    /** Organization use cases. */
    private final CoinGrantOrganizationService organization;

    /**
     * Manual grants of every cohort of the organization, one row per student.
     * @param page zero-based page number
     * @param size page size
     * @param from inclusive window lower bound
     * @param to exclusive window upper bound
     * @param filter course, person, student, operation and void state
     * @return one page, newest first
     */
    @Operation(summary = "Manual grants of the organization", description = "One row per student of each grant, "
            + "newest first, ties broken by id. Voided means a reversal entry points at the grant: the grant "
            + "itself never changes. No names: the front resolves them by student_id and requested_by.")
    @GetMapping("/entries")
    @AnalyticRead
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.ECONOMY_READ, legacyRoles = "ADMIN")
    public CoinGrantEntriesPage entries(
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page number") int page,
            @RequestParam(defaultValue = "10") @Parameter(description = "Page size up to "
                    + LedgerHistoryQuery.MAX_PAGE_SIZE) int size,
            @RequestParam(required = false) @Parameter(description = "Inclusive window lower bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = "Exclusive window upper bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to,
            @ParameterObject CoinGrantEntriesFilter filter) {
        return organization.entries(CoinGrantEntriesQuery.of(page, size, from, to, filter));
    }

    /**
     * What the admin may do by hand in the organization, before choosing a cohort.
     * @return the configuration in force
     */
    @Operation(summary = "What the admin may do by hand", description = "The policy of a cohort plus can_void. "
            + "A 403 means the caller cannot make grants: the front hides the button.")
    @GetMapping("/policy")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COINS_GRANT, legacyRoles = "ADMIN")
    public CoinGrantOrganizationPolicyResponse policy() {
        return organization.policy();
    }
}
