package ar.edu.utn.frc.tup.p4.entity.messaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Idempotency record for a consumed message, with no business data or foreign
 * key. The technical primary key allows global events to have a null
 * organization_id; unique indexes enforce idempotency in the schema.
 */
@Entity
@Table(name = "processed_events")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProcessedEventEntity {

    /** Longitud de un identificador UUID en texto. */
    private static final int UUID_LENGTH = 36;

    /** Longitud maxima de los nombres de tipo y de servicio. */
    private static final int NAME_LENGTH = 60;

    /** Technical row key. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    /** Organization of the processed message; null only for the global event. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "organization_id", length = UUID_LENGTH, updatable = false)
    private String organizationId;

    /** eventId del sobre del mensaje procesado. */
    @Column(name = "event_id", length = UUID_LENGTH, nullable = false, updatable = false)
    private String eventId;

    /** eventType del sobre del mensaje procesado. */
    @Column(name = "event_type", length = NAME_LENGTH, nullable = false)
    private String eventType;

    /** producer del sobre: el servicio del que vino el mensaje. */
    @Column(name = "source_service", length = NAME_LENGTH, nullable = false)
    private String sourceService;

    /** Instante de insercion, tomado del reloj de la base y no del cliente. */
    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    /**
     * Respuesta ya producida para este mensaje, como JSON crudo.
     * Solo se puebla para comandos que deben una respuesta explicita.
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "result_payload")
    private String resultPayload;

    /** Identificador del actor que creo la fila. */
    @Column(name = "created_user", length = UUID_LENGTH, nullable = false)
    private String createdUser;

    /** Instante de creacion de la fila. */
    @Column(name = "created_datetime", nullable = false, insertable = false, updatable = false)
    private Instant createdDatetime;

    /** Identificador del actor que actualizo la fila por ultima vez. */
    @Column(name = "last_updated_user", length = UUID_LENGTH, nullable = false)
    private String lastUpdatedUser;

    /** Instante de la ultima actualizacion de la fila. */
    @Column(name = "last_updated_datetime", nullable = false, insertable = false, updatable = false)
    private Instant lastUpdatedDatetime;

    /** Marca de actividad logica, obligatoria en toda tabla del servicio. */
    @Column(name = "is_active", nullable = false)
    private Boolean isActive;
}
