package ar.edu.utn.frc.tup.p4.controllers;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.coins.CohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.CohortReportGuard;
import ar.edu.utn.frc.tup.p4.shared.AnalyticRead;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Coins reconciliation report of a cohort, ADMIN only (G12-HU04a). Reconciles
 * on demand with the same service as the job and only reports: never corrects.
 */
@RestController
@RequestMapping("${app.api.private-path}/courses/{courseId}/coins-reconciliation")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.reconciliation.enabled", havingValue = "true", matchIfMissing = false)
@Tag(name = "Coins Reconciliation", description = "totalBalance checked against the coins ledger, ADMIN only")
public class CoinsReconciliationController {

    /** Per-account reconciliation in short transactions. */
    private final BalanceReconciliationService balanceReconciliationService;

    /**
     * Refuses cohorts of another organization; absent when the Courses
     * lookups are off.
     */
    private final ObjectProvider<CohortReportGuard> cohortGuard;

    /**
     * Reconciles every account of the cohort, active and inactive.
     * @param courseId external cohort
     * @param batchSize accounts per batch
     * @return one result per account, plus the ones that could not be verified
     */
    @Operation(
            summary = "Coins reconciliation report of a cohort",
            description = "Checks totalBalance of every account of the cohort against the coins ledger. "
                    + "Read only: a discrepancy is reported, never corrected.")
    @GetMapping
    @AnalyticRead
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.RECONCILIATION_READ, legacyRoles = "ADMIN")
    public CohortReconciliationReport cohortReport(
            @PathVariable @Parameter(description = "External cohort identifier") String courseId,
            @RequestParam(defaultValue = "200") @Parameter(description = "Accounts per batch, from 1 to 500")
            int batchSize) {
        cohortGuard.ifAvailable(guard -> guard.requireInOrganization(courseId));
        return balanceReconciliationService.requestCohortReport(courseId, batchSize);
    }
}
