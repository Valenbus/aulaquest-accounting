package ar.edu.utn.frc.tup.p4.dtos.lives;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Resumen de una corrida completa de la conciliacion de vidas. Solo cuenta
 * resultados: el detalle de cada cuenta ya quedo en su linea de log.
 * @param checkedAccounts cuentas revisadas, activas e inactivas
 * @param consistentAccounts cuentas sin diferencias
 * @param discrepancyAccounts cuentas con algun contador distinto del ledger
 * @param inconclusiveAccounts cuentas sin diagnostico posible
 * @param flaggedAccountIds cuentas con discrepancia o no concluyentes
 * @param startedAt inicio de la corrida
 * @param finishedAt fin de la corrida
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por componente: el javadoc supera 6 lineas
public record LivesReconciliationRunSummary(int checkedAccounts, int consistentAccounts, int discrepancyAccounts,
                                            int inconclusiveAccounts, List<UUID> flaggedAccountIds,
                                            Instant startedAt, Instant finishedAt) {

    /**
     * Copia defensiva de las cuentas marcadas.
     * @param checkedAccounts cuentas revisadas
     * @param consistentAccounts cuentas consistentes
     * @param discrepancyAccounts cuentas con discrepancia
     * @param inconclusiveAccounts cuentas no concluyentes
     * @param flaggedAccountIds cuentas a revisar
     * @param startedAt inicio
     * @param finishedAt fin
     */
    public LivesReconciliationRunSummary {
        flaggedAccountIds = List.copyOf(flaggedAccountIds);
    }
}
