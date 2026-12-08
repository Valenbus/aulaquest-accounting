package ar.edu.utn.frc.tup.p4.dtos.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Payload de LIFE_DEBITED, segun el contrato asyncapi. Sigue la forma de
 * LIFE_CREDITED, con quantity (positiva) en lugar de livesAwarded.
 * @param studentId alumno externo
 * @param courseId cohorte externa de la cuenta
 * @param quantity vidas debitadas, sin signo: el sentido lo da movementType
 * @param currentLives vidas de la cuenta despues del asiento
 * @param movementType tipo de debito
 * @param sourceReferenceId challengeId del desafio desaprobado
 * @param neverLostALife true exactamente cuando totalLivesLost es cero (#284);
 *     false tras una perdida; un ajuste de recuperacion no toca ese contador
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por componente: el javadoc supera 6 lineas
public record LifeDebitedPayload(String studentId, String courseId, int quantity, int currentLives,
                                 LifeMovementType movementType, String sourceReferenceId,
                                 @JsonProperty("never_lost_a_life") boolean neverLostALife) {
}
