package ar.edu.utn.frc.tup.p4.dtos.lives;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;

/**
 * Diagnostico de todas las cuentas de una cohorte, activas e inactivas. Cada
 * cuenta se concilia por separado: nunca se suman cohortes ni cuentas.
 * @param courseCohortId cohorte recorrida
 * @param results un resultado por cuenta, incluidos los no concluyentes
 * @param finishedAt instante en que termino el recorrido
 */
public record LivesCohortReconciliationReport(
        @JsonProperty("course_cohort_id") String courseCohortId,
        List<LivesReconciliationResult> results,
        @JsonProperty("finished_at") Instant finishedAt) {

    /**
     * Copia defensiva de los resultados.
     * @param courseCohortId cohorte recorrida
     * @param results resultados por cuenta
     * @param finishedAt instante de fin
     */
    public LivesCohortReconciliationReport {
        results = List.copyOf(results);
    }
}
