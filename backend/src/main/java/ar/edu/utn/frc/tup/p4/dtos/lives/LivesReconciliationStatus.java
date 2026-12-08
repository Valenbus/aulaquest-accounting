package ar.edu.utn.frc.tup.p4.dtos.lives;

/** Resultado de conciliar los contadores de vidas de una cuenta contra su ledger. */
public enum LivesReconciliationStatus {

    /** currentLives y totalLivesLost coinciden con lo reconstruido. */
    CONSISTENT,
    /** Al menos uno de los dos contadores no coincide. */
    DISCREPANCY,
    /** No se pudo concluir: historial incompleto o fallo al leer. */
    INCONCLUSIVE
}
