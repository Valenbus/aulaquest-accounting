package ar.edu.utn.frc.tup.p4.controllers.lives;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesCohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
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
 * Reporte de la conciliacion de vidas de una cohorte, solo para ADMIN. Concilia
 * a pedido con el mismo servicio que el job y solo informa: nunca corrige. La
 * auditoria del pedido la escribe el servicio, como en monedas.
 */
@RestController
@RequestMapping("${app.api.private-path}/courses/{courseId}/lives-reconciliation")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lives.reconciliation.enabled", havingValue = "true", matchIfMissing = false)
@Tag(name = "Lives Reconciliation", description = "Lives counters checked against the lives ledger, ADMIN only")
public class LivesReconciliationController {

    /** Conciliacion por cuenta, en transacciones cortas, y la auditoria del reporte. */
    private final LivesReconciliationService livesReconciliationService;

    /**
     * Refuses cohorts of another organization; absent when the Courses
     * lookups are off.
     */
    private final ObjectProvider<CohortReportGuard> cohortGuard;

    /**
     * Concilia todas las cuentas de la cohorte, activas e inactivas.
     * @param courseId cohorte externa
     * @param batchSize cuentas por lote
     * @return un resultado por cuenta, con los valores observados y reconstruidos
     */
    @Operation(
            summary = "Lives reconciliation report of a cohort",
            description = "Checks currentLives and totalLivesLost of every account of the cohort against the "
                    + "lives ledger. Read only: a discrepancy is reported, never corrected.")
    @GetMapping
    @AnalyticRead
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.RECONCILIATION_READ, legacyRoles = "ADMIN")
    public LivesCohortReconciliationReport cohortReport(
            @PathVariable @Parameter(description = "External cohort identifier") String courseId,
            @RequestParam(defaultValue = "200") @Parameter(description = "Accounts per batch, from 1 to 500")
            int batchSize) {
        cohortGuard.ifAvailable(guard -> guard.requireInOrganization(courseId));
        return livesReconciliationService.requestCohortReport(courseId, batchSize);
    }
}
