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
 * Mensaje de salida esperando ser publicado al bus.
 * La fila se inserta en la misma transaccion que el cambio de negocio que la
 * origino, asi que estado y evento nunca pueden contradecirse. El relay lee
 * las filas sin publicar, las manda al bus y recien despues marca publishedAt.
 */
@Entity
@Table(name = "outbox_events")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutboxEventEntity {

    /** Longitud de un identificador UUID en texto. */
    private static final int UUID_LENGTH = 36;

    /** Longitud maxima de la clave de ruteo. */
    private static final int AGGREGATE_TYPE_LENGTH = 60;

    /** Longitud maxima de la clave de particion y del tipo de evento. */
    private static final int KEY_LENGTH = 100;

    /** Largo de un traceparent W3C, el unico formato que se guarda. */
    private static final int TRACEPARENT_LENGTH = 55;

    /**
     * Clave subrogada que fija el orden de publicacion. Clave primaria.
     * Es la unica PK numerica del servicio: el relay publica en orden y dos
     * filas de la misma transaccion pueden empatar en fecha de creacion.
     */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    /**
     * Identificador del evento que se publica.
     * Lo escribe la transaccion de negocio y el relay lo publica tal cual: si
     * lo generara al publicar, cada reintento produciria un evento distinto.
     */
    @Column(name = "event_id", length = UUID_LENGTH, nullable = false, updatable = false, unique = true)
    private String eventId;

    /**
     * Organization of the event account; null only for the global catalog.
     * The relay sends it as the Kafka organization_id header when present.
     */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "organization_id", length = UUID_LENGTH, updatable = false)
    private String organizationId;

    /** Clave de ruteo que resuelve el topico destino. */
    @Column(name = "aggregate_type", length = AGGREGATE_TYPE_LENGTH, nullable = false)
    private String aggregateType;

    /** Identificador del agregado al que se refiere el evento. */
    @Column(name = "aggregate_id", length = UUID_LENGTH, nullable = false)
    private String aggregateId;

    /** Key del mensaje de Kafka, con la forma studentId:courseId. */
    @Column(name = "partition_key", length = KEY_LENGTH, nullable = false)
    private String partitionKey;

    /** Tipo del evento que se publica. */
    @Column(name = "event_type", length = KEY_LENGTH, nullable = false)
    private String eventType;

    /** Contenido de negocio como JSON crudo, del dominio que lo publica. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", nullable = false)
    private String payload;

    /**
     * Traza W3C del trabajo que escribio la fila. El relay la manda como
     * header traceparent. Nula si no habia una traza valida.
     */
    @Column(name = "traceparent", length = TRACEPARENT_LENGTH)
    private String traceparent;

    /** Instante en que el broker confirmo. Nulo mientras esta pendiente. */
    @Column(name = "published_at")
    private Instant publishedAt;

    /** Identificador del actor que creo la fila. */
    @Column(name = "created_user", length = UUID_LENGTH, nullable = false)
    private String createdUser;

    /** Instante de creacion, usado tambien como timestamp del sobre. */
    @Column(name = "created_datetime", nullable = false, insertable = false, updatable = false)
    private Instant createdDatetime;

    /** Identificador del actor que actualizo la fila por ultima vez. */
    @Column(name = "last_updated_user", length = UUID_LENGTH, nullable = false)
    private String lastUpdatedUser;

    /**
     * Desde cuando la fila esta pendiente: su alta, o el rearmado de un
     * reenvio. Lo pone MySQL (DEFAULT) y lo reescribe solo rearmOrReinsert.
     */
    @Column(name = "pending_since_datetime", nullable = false, insertable = false, updatable = false)
    private Instant pendingSinceDatetime;

    /** Instante de la ultima actualizacion de la fila. */
    @Column(name = "last_updated_datetime", nullable = false, insertable = false, updatable = false)
    private Instant lastUpdatedDatetime;

    /** Marca de actividad logica, obligatoria en toda tabla del servicio. */
    @Column(name = "is_active", nullable = false)
    private Boolean isActive;
}
