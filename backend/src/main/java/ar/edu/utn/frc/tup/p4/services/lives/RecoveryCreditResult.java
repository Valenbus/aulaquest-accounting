package ar.edu.utn.frc.tup.p4.services.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import java.util.Optional;

/**
 * Resultado de un crédito de recuperación. El asiento está vacío cuando el
 * alumno ya estaba en el máximo y no se acreditó nada.
 * @param entry asiento CHALLENGE_RECOVERY_CREDIT, vacío si no se acreditó
 * @param currentLives vidas leídas bajo el lock, antes de acreditar
 * @param maxLives máximo de PAR-12 con el que se decidió
 */
public record RecoveryCreditResult(Optional<LivesLedgerEntryEntity> entry, int currentLives, int maxLives) {

    /**
     * Crédito aplicado.
     * @param entry asiento escrito
     * @param currentLives vidas antes de acreditar
     * @param maxLives máximo vigente
     * @return el resultado con asiento
     */
    public static RecoveryCreditResult applied(LivesLedgerEntryEntity entry, int currentLives, int maxLives) {
        return new RecoveryCreditResult(Optional.of(entry), currentLives, maxLives);
    }

    /**
     * Sin crédito: ya estaba en el máximo, o sobre él.
     * @param currentLives vidas del alumno
     * @param maxLives máximo vigente
     * @return el resultado sin asiento
     */
    public static RecoveryCreditResult atMaximum(int currentLives, int maxLives) {
        return new RecoveryCreditResult(Optional.empty(), currentLives, maxLives);
    }

    /** @return si se acreditó una vida y hay asiento */
    public boolean credited() {
        return entry.isPresent();
    }
}
