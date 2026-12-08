package ar.edu.utn.frc.tup.p4.dtos.audit;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * Donde esta una cohorte archivada respecto de su retencion.
 * @param cohort la cohorte y la fecha de su archivado
 * @param expiresAt archivado mas PAR-16 anios: desde ahi sus lineas se borran
 * @param stage en que etapa esta hoy
 */
public record CohortRetention(ArchivedCohort cohort, LocalDateTime expiresAt, RetentionStage stage) {

    /**
     * Valida la etapa.
     * @param cohort la cohorte
     * @param expiresAt vencimiento
     * @param stage etapa
     */
    public CohortRetention {
        Objects.requireNonNull(cohort, "cohort");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(stage, "stage");
    }
}
