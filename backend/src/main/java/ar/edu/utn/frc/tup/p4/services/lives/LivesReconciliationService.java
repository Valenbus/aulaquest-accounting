package ar.edu.utn.frc.tup.p4.services.lives;

import ar.edu.utn.frc.tup.p4.dtos.lives.LivesCohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationResult;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationRunSummary;
import java.util.UUID;

/**
 * Diagnostico de currentLives y totalLivesLost contra el ledger de vidas
 * (LivesReconiliationJob del modelo, 2.a). Solo informa: nunca corrige un
 * contador. reservedLives no se concilia: depende de life_holds (Persona 6).
 */
public interface LivesReconciliationService {

    /**
     * Concilia una cuenta en su propia transaccion corta: bloquea la cuenta y
     * despues suma el ledger, para leer los dos en la misma foto.
     * @param accountId cuenta a conciliar
     * @return diagnostico de la cuenta
     */
    LivesReconciliationResult reconcileAccount(UUID accountId);

    /**
     * Concilia en lotes todas las cuentas de una cohorte, activas e inactivas.
     * Un fallo en una cuenta queda como INCONCLUSIVE y no corta el recorrido.
     * @param courseCohortId cohorte a recorrer
     * @param batchSize tamano de lote, entre 1 y 500
     * @return diagnostico de la cohorte
     */
    LivesCohortReconciliationReport reconcileCohort(String courseCohortId, int batchSize);

    /**
     * El reporte que pide un ADMIN: concilia la cohorte igual que
     * {@link #reconcileCohort} y deja la linea LIVES_RECONCILIATION_REQUESTED,
     * con el ADMIN como actor y solo los totales. El job no pasa por aca.
     * @param courseCohortId cohorte a recorrer
     * @param batchSize tamano de lote, entre 1 y 500
     * @return diagnostico de la cohorte
     */
    LivesCohortReconciliationReport requestCohortReport(String courseCohortId, int batchSize);

    /**
     * Concilia en lotes todas las cuentas de todas las cohortes, una por una y
     * cada una en su propia transaccion corta. Es la corrida del job programado.
     * Un fallo en una cuenta queda como INCONCLUSIVE y no corta el recorrido.
     * @param batchSize tamano de lote, entre 1 y 500
     * @return resumen de la corrida
     */
    LivesReconciliationRunSummary reconcileAll(int batchSize);
}
