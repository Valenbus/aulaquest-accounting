package ar.edu.utn.frc.tup.p4.dtos.challenges;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Respuesta de éxito (201 Created) de {@code POST .../challenge-reservations}.
 * {@code reservedItems} puede venir vacía si no había ítems equipados
 * aplicables — no es un error.
 * @param lifeHoldId identificador del life_hold creado (o el ya existente, en un reintento);
 *                   {@code null} cuando el intento no puso una vida en juego
 * @param studentId alumno dueño de la reserva
 * @param courseId curso al que pertenece la cuenta
 * @param challengeId desafío para el que se reservó
 * @param reservedItems ítems equipados que quedaron RESERVED para este intento
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeReservationResponse(
        @JsonProperty("life_hold_id") String lifeHoldId,
        @JsonProperty("student_id") String studentId,
        @JsonProperty("course_id") String courseId,
        @JsonProperty("challenge_id") String challengeId,
        @JsonProperty("reserved_items") List<ReservedItem> reservedItems) {
}
