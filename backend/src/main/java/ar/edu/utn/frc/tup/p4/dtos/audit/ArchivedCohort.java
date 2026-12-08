package ar.edu.utn.frc.tup.p4.dtos.audit;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Una cohorte cuyo archivado termino: de esa fecha cuelga la retencion de sus
 * lineas de auditoria.
 * @param organizationId organizacion dueña (cohort_archive_jobs.organization_id)
 * @param courseCohortId id de la cohorte, como lo manda Cursos
 * @param archivedAt cohort_archive_jobs.completed_datetime, en UTC
 */
public record ArchivedCohort(String organizationId, String courseCohortId, LocalDateTime archivedAt) {

    /**
     * Valida la cohorte.
     * @param organizationId organizacion de la cohorte
     * @param courseCohortId id de la cohorte
     * @param archivedAt fin del archivado
     */
    public ArchivedCohort {
        Objects.requireNonNull(organizationId, "organizationId");
        Objects.requireNonNull(courseCohortId, "courseCohortId");
        Objects.requireNonNull(archivedAt, "archivedAt");
    }
}
