package ar.edu.utn.frc.tup.p4.services.lives;

import java.util.UUID;

/**
 * Crédito de vida de un desafío de recuperación aprobado (RF-REC-04). Lo
 * llama la liquidación de CHALLENGE_COMPLETED con challenge_type = LIVES.
 */
@SuppressWarnings("PMD.CommentSize")
public interface LifeCreditService {

    /**
     * Acredita una vida truncada al máximo de PAR-12, sin exigir 0 vidas: esa
     * regla la aplica Roadmap al abrir el intento. Si el alumno ya está en el
     * máximo (o sobre él) no toca la cuenta ni el ledger. Se une a la
     * transacción del orquestador y no registra idempotencia.
     * @param eventId liquidación CHALLENGE_COMPLETED en curso, para correlación
     * @param accountId cuenta ya resuelta y bloqueada por el orquestador
     * @param challengeId desafío de recuperación que originó el crédito
     * @return el asiento (si se acreditó) con las vidas y el máximo usados
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException
     *         cuando la cuenta está inactiva
     */
    RecoveryCreditResult applyRecoveryCredit(String eventId, UUID accountId, String challengeId);
}
