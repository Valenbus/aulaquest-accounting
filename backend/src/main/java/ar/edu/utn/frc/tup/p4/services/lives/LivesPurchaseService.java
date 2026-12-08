package ar.edu.utn.frc.tup.p4.services.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import java.util.Optional;

/**
 * Credito de vidas por compra directa confirmada por Mercado (accounting-modelo.md
 * 4.a.b.b). Solo acredita: el cobro ya lo resolvio el protocolo de holds.
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por parametro: el javadoc supera 6 lineas
public interface LivesPurchaseService {

    /**
     * Acredita min(quantity, max(0, maxLives - currentLives)), aunque sea cero, dentro
     * de la transaccion del handler (MANDATORY), sin registrar idempotencia.
     * @param eventId mensaje de entrada, para la auditoria
     * @param sourceService producer del evento: el actor de la auditoria
     * @param studentId alumno externo
     * @param courseId cohorte externa de la cuenta
     * @param orderId orden de Mercado, usada como sourceReferenceId
     * @param quantity vidas compradas, mayor a cero
     * @return el asiento persistido, o vacio si esa orden ya habia acreditado vidas
     */
    Optional<LivesLedgerEntryEntity> applyPurchaseCredit(String eventId, String sourceService, String studentId,
                                                         String courseId, String orderId, int quantity);
}
