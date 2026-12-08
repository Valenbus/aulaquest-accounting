package ar.edu.utn.frc.tup.p4.dtos.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;

/**
 * Payload de LIFE_MOVEMENT_REVERSED: el asiento compensatorio de una reversion.
 * Sigue la forma de LIFE_CREDITED y LIFE_DEBITED, con quantity con signo (el cambio
 * efectivo: una perdida revertida devuelve 1, o 0 si la cuenta esta en el maximo de PAR-12,
 * y un credito revertido es negativo) y el asiento revertido. El motivo no se publica: es texto
 * libre y puede traer datos personales; queda solo en el ledger, como en
 * MOVEMENT_REVERSED de monedas.
 * @param studentId alumno externo
 * @param courseId cohorte externa de la cuenta
 * @param quantity cambio efectivo de vidas, truncado en el maximo, con signo
 * @param currentLives vidas de la cuenta despues del asiento
 * @param movementType siempre LIFE_REVERSAL
 * @param sourceReferenceId la misma referencia que el asiento revertido
 * @param neverLostALife true exactamente cuando totalLivesLost es cero despues del asiento (#284);
 *     una reversion puede devolver el valor a true
 * @param reversionOfId asiento revertido; ausente si la recuperacion no dejo asiento
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por componente: el javadoc supera 6 lineas
public record LifeMovementReversedPayload(String studentId, String courseId, int quantity, int currentLives,
                                          LifeMovementType movementType, String sourceReferenceId,
                                          @JsonProperty("never_lost_a_life") boolean neverLostALife,
                                          @JsonInclude(JsonInclude.Include.NON_NULL)
                                          UUID reversionOfId) {
}
