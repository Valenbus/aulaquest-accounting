package ar.edu.utn.frc.tup.p4.dtos.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * Fila del historial de vidas, con la relacion de reversion ya resuelta.
 * @param id identificador del asiento
 * @param quantity cambio efectivo de vidas, con signo
 * @param livesAfter vidas de la cuenta despues del asiento
 * @param movementType tipo de movimiento
 * @param sourceReferenceId referencia de negocio (matricula, challengeId u orderId)
 * @param description nota opcional del asiento
 * @param createdDatetime instante de registro, en UTC
 * @param reversionOfId asiento original si esta fila es una reversion, o null
 * @param reversedByEntryId reversion que compensa esta fila, o null
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por parametro: el javadoc supera 6 lineas
public record LivesLedgerEntryView(
        UUID id,
        int quantity,
        @JsonProperty("lives_after") int livesAfter,
        @JsonProperty("movement_type") LifeMovementType movementType,
        @JsonProperty("source_reference_id") String sourceReferenceId,
        String description,
        @JsonProperty("created_datetime") ZonedDateTime createdDatetime,
        @JsonProperty("reversion_of_id") UUID reversionOfId,
        @JsonProperty("reversed_by_entry_id") UUID reversedByEntryId) {
}
