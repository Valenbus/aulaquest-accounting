package ar.edu.utn.frc.tup.p4.dtos.challenges;

import java.util.List;

/**
 * Un CHALLENGE_COMPLETED cuya identidad se pudo leer pero que no se puede
 * liquidar porque un campo de Motor falta o viene mal formado: challengeType,
 * result.status, resources, resources.coins o resources.activeItem. Solo la
 * identidad rota va al DLT. Se rechaza con LIQUIDATION_REJECTED antes de
 * tocar la base.
 * @param eventId identificador del evento, usado para idempotencia y como correlationId
 * @param producer servicio emisor según el sobre, registrado con la idempotencia
 * @param studentId alumno dueño del intento (id externo de Cursos)
 * @param courseId curso al que pertenece el intento (id externo de Cursos)
 * @param challengeId intento de Motor (su id_attempt)
 * @param invalidFields nombres de los campos que fallaron, tal como los manda Motor
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeInvalidPayloadCommand(String eventId, String producer, String studentId, String courseId,
                                             String challengeId, List<String> invalidFields) implements ClosureIdentity {

    /** Copia defensiva de la lista de campos. */
    public ChallengeInvalidPayloadCommand {
        invalidFields = List.copyOf(invalidFields);
    }
}
