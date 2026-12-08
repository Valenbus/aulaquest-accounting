package ar.edu.utn.frc.tup.p4.dtos.audit;

/**
 * Plazo de la retencion de auditoria, tal como lo publica Backoffice: cuantos
 * anios se conservan las lineas de una cohorte desde su archivado (PAR-16). Sin
 * preaviso (decision del 2026-10-23): al vencer se borran.
 * @param retentionYears PAR-16, anios desde el archivado; al menos 1
 */
public record RetentionParameters(int retentionYears) {

    /** Menor retencion valida: un anio. */
    private static final int MIN_RETENTION_YEARS = 1;

    /**
     * Valida el plazo.
     * @param retentionYears anios de retencion
     */
    public RetentionParameters {
        if (retentionYears < MIN_RETENTION_YEARS) {
            throw new IllegalArgumentException("Retention years must be at least 1");
        }
    }
}
