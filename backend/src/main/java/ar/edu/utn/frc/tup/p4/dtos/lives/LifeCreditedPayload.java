package ar.edu.utn.frc.tup.p4.dtos.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Payload de LIFE_CREDITED, con los nombres exactos de accounting-modelo.md
 * (4.a.b.a y 4.a.b.b). livesAwarded es el delta aplicado, no lo pedido: una
 * compra con la cuenta al maximo publica cero.
 * @param studentId alumno externo
 * @param courseId cohorte externa de la cuenta
 * @param livesAwarded vidas efectivamente acreditadas
 * @param currentLives vidas de la cuenta despues del asiento
 * @param movementType tipo de credito
 * @param sourceReferenceId matricula, challengeId u orderId del asiento
 * @param neverLostALife true exactamente cuando totalLivesLost es cero (#284).
 *     El nombre de cable va explicito: SNAKE_CASE lo escribiria never_lost_alife
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por componente: el javadoc supera 6 lineas
public record LifeCreditedPayload(String studentId, String courseId, int livesAwarded, int currentLives,
                                  LifeMovementType movementType, String sourceReferenceId,
                                  @JsonProperty("never_lost_a_life") boolean neverLostALife) {
}
