package ar.edu.utn.frc.tup.p4.dtos.accounts;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Los contadores guardados de una cuenta, leidos sin lock para una conciliacion
 * por lotes. Es una foto: la conciliacion confirma con lock cualquier cuenta que
 * no cuadre antes de alertar.
 * @param accountId cuenta
 * @param studentId alumno externo
 * @param courseCohortId cohorte externa
 * @param totalBalance saldo total guardado
 * @param currentLives vidas guardadas
 * @param totalLivesLost vidas perdidas guardadas
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record AccountReconciliationSnapshot(UUID accountId, String studentId, String courseCohortId,
                                            BigDecimal totalBalance, int currentLives, int totalLivesLost) {

    /**
     * La identidad de la cuenta.
     * @return alumno y cohorte
     */
    public AccountKey key() {
        return new AccountKey(studentId, courseCohortId);
    }
}
