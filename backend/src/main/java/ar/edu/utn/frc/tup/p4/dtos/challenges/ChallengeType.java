package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * Tipo de desafío informado por Motor en {@code payload.challenge_type}.
 * Confirmado contra el contrato de Motor (G09, 2026-09-27): es un campo
 * distinto de {@code content_type} (ese es {@code THEORETICAL}/{@code PRACTICAL},
 * decorativo, no rutea nada — no confundirlos). Determina a qué rama rutea
 * {@code resolveAttempt}: {@code NORMAL}/{@code LLM} van a la liquidación
 * completa (monedas + vida + ítems); {@code LIVES} es la recuperación de
 * vida, sin hold, sin monedas, sin ítems. Solo se guarda en
 * challenge_settlements, como dato del cierre registrado.
 */
@SuppressWarnings("PMD.CommentSize")
public enum ChallengeType {
    /** Desafío normal: liquidación completa de monedas, vida e ítems. */
    NORMAL,
    /** Desafío asistido por LLM: misma liquidación que NORMAL. */
    LLM,
    /** Recuperación de vida: solo acredita 1 vida si aprueba, sin hold. */
    LIVES
}
