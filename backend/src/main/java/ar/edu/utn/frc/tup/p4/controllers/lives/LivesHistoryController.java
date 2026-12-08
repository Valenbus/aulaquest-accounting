package ar.edu.utn.frc.tup.p4.controllers.lives;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesHistoryPage;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesHistoryQuery;
import ar.edu.utn.frc.tup.p4.repositories.lives.JpaLivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.lives.LivesHistoryService;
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
 * Los dos historiales de vidas del modelo (seccion 3), bajo la ruta privada.
 * PROFESSOR no tiene acceso: el modelo lo limita al estado de cuenta. Se carga
 * con los mismos dos flags que LivesHistoryServiceImpl.
 */
@RestController
@RequestMapping("${app.api.private-path}/courses/{courseId}/accounts")
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"app.lives.history.enabled", "app.accounts.queries-enabled"}, havingValue = "true",
        matchIfMissing = false)
@Tag(name = "Lives History", description = "Immutable lives movement history of student accounts")
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por parametro: el javadoc supera 6 lineas
public class LivesHistoryController {

    /** Caso de uso que resuelve identidad, cuenta y paginado. */
    private final LivesHistoryService livesHistoryService;

    /**
     * Historial propio del alumno autenticado en esta cohorte.
     * @param courseId cohorte externa
     * @param page numero de pagina, desde cero
     * @param size tamano de pagina
     * @param from limite inferior inclusivo, ISO-8601 con zona
     * @param to limite superior exclusivo, ISO-8601 con zona
     * @return una pagina de movimientos, del mas nuevo al mas viejo
     */
    @Operation(
            summary = "Own lives movement history",
            description = "Lives movement history of the authenticated student in this cohort. "
                    + "An account without history is an empty page; without an account yet it is a 404 "
                    + "ACCOUNTING_ACCOUNT_PROVISIONING, like GET /me.")
    @GetMapping("/me/lives-movements")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.LIVES_SELF_READ, legacyRoles = "STUDENT")
    public LivesHistoryPage ownHistory(
            @PathVariable @Parameter(description = "External cohort identifier") String courseId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page number") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size up to "
                    + JpaLivesLedgerRepository.MAX_PAGE_SIZE) int size,
            @RequestParam(required = false) @Parameter(description = "Inclusive window lower bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = "Exclusive window upper bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to) {
        return livesHistoryService.currentStudentHistory(courseId, new LivesHistoryQuery(page, size, from, to));
    }

    /**
     * Historial de un alumno explicito en esta cohorte, solo ADMIN.
     * @param courseId cohorte externa
     * @param studentId alumno externo
     * @param page numero de pagina, desde cero
     * @param size tamano de pagina
     * @param from limite inferior inclusivo, ISO-8601 con zona
     * @param to limite superior exclusivo, ISO-8601 con zona
     * @return una pagina de movimientos, del mas nuevo al mas viejo
     */
    @Operation(
            summary = "Explicit student lives movement history",
            description = "Lives movement history of one student in this cohort, restricted to ADMIN. "
                    + "An account without history is an empty page; a student without an account is a 404 "
                    + "ACCOUNTING_ACCOUNT_NOT_FOUND.")
    @GetMapping("/{studentId}/lives-movements")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.LIVES_READ, legacyRoles = "ADMIN")
    public LivesHistoryPage explicitHistory(
            @PathVariable @Parameter(description = "External cohort identifier") String courseId,
            @PathVariable @Parameter(description = "Exact external student identifier") String studentId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page number") int page,
            @RequestParam(defaultValue = "20") @Parameter(description = "Page size up to "
                    + JpaLivesLedgerRepository.MAX_PAGE_SIZE) int size,
            @RequestParam(required = false) @Parameter(description = "Inclusive window lower bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime from,
            @RequestParam(required = false) @Parameter(description = "Exclusive window upper bound, ISO-8601 with zone")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) ZonedDateTime to) {
        return livesHistoryService.adminHistory(studentId, courseId, new LivesHistoryQuery(page, size, from, to));
    }
}
