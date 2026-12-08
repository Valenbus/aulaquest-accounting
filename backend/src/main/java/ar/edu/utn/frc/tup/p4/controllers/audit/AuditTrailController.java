package ar.edu.utn.frc.tup.p4.controllers.audit;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailPage;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailQuery;
import ar.edu.utn.frc.tup.p4.services.audit.AuditTrailService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.ZonedDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Consulta de auditoria de la cuenta de un alumno, solo ADMIN (B1): las
 * lineas de AuditLogger guardadas en audit_entries. Se carga con
 * app.audit.query.enabled.
 */
@RestController
@RequestMapping("${app.api.private-path}/courses/{courseId}/accounts")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.audit.query.enabled", havingValue = "true")
@Tag(name = "Audit Trail", description = "Audited actions on a student account, for ADMIN")
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por parametro: el javadoc supera 6 lineas
public class AuditTrailController {

    /** Caso de uso que resuelve identidad, cuenta y paginado. */
    private final AuditTrailService auditTrailService;

    /**
     * Lineas de auditoria de un alumno explicito en esta cohorte, solo ADMIN.
     * @param courseId cohorte externa
     * @param studentId alumno externo
     * @param page numero de pagina, desde cero
     * @param size tamano de pagina
     * @param from limite inferior inclusivo, ISO-8601 con zona
     * @param to limite superior exclusivo, ISO-8601 con zona
     * @return una pagina de lineas, de la mas nueva a la mas vieja
     */
    @Operation(
            summary = "Audit trail of a student account",
            description = "Audited actions on the account of one student in this cohort: who did what, on what "
                    + "and with which result. Restricted to ADMIN, and every query is audited too. "
                    + "A student without an account is a 404 ACCOUNTING_ACCOUNT_NOT_FOUND.")
    @GetMapping("/{studentId}/audit-trail")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.AUDIT_READ, legacyRoles = "ADMIN")
    public AuditTrailPage adminTrail(
            @PathVariable @Parameter(description = "External cohort identifier") String courseId,
            @PathVariable @Parameter(description = "Exact external student identifier") String studentId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page number") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size up to "
                    + AuditTrailQuery.MAX_PAGE_SIZE) int size,
            @RequestParam(required = false) @Parameter(description = "Inclusive window lower bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = "Exclusive window upper bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to) {
        return auditTrailService.adminTrail(studentId, courseId, new AuditTrailQuery(page, size, from, to));
    }
}
