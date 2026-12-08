package ar.edu.utn.frc.tup.p4.dtos.lives;

import ar.edu.utn.frc.tup.p4.dtos.AccountingResultCode;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.UUID;

/**
 * Diagnostico de una cuenta: valores observados, reconstruidos y diferencias,
 * separados para currentLives y totalLivesLost. Nunca implica una correccion.
 * Los valores son null cuando el resultado es INCONCLUSIVE por un fallo de lectura.
 * @param accountId cuenta conciliada
 * @param studentId alumno de la cuenta, o null si no se pudo leer
 * @param courseCohortId cohorte de la cuenta, o null si no se pudo leer
 * @param observedCurrentLives currentLives guardado en la cuenta
 * @param reconstructedCurrentLives suma de quantity del ledger
 * @param observedTotalLivesLost totalLivesLost guardado en la cuenta
 * @param reconstructedTotalLivesLost perdidas netas segun el ledger
 * @param status resultado del diagnostico
 * @param detail motivo cuando no es CONSISTENT, o null
 * @param code ACCOUNTING_RECONCILIATION_FAILED si la cuenta no se pudo leer, o null; el front traduce este
 * @param checkedAt instante de la verificacion
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por componente: el javadoc supera 6 lineas
public record LivesReconciliationResult(
        @JsonProperty("account_id") UUID accountId,
        @JsonProperty("student_id") String studentId,
        @JsonProperty("course_cohort_id") String courseCohortId,
        @JsonProperty("observed_current_lives") Integer observedCurrentLives,
        @JsonProperty("reconstructed_current_lives") Long reconstructedCurrentLives,
        @JsonProperty("observed_total_lives_lost") Integer observedTotalLivesLost,
        @JsonProperty("reconstructed_total_lives_lost") Long reconstructedTotalLivesLost,
        LivesReconciliationStatus status,
        String detail,
        AccountingResultCode code,
        @JsonProperty("checked_at") Instant checkedAt) {
}
