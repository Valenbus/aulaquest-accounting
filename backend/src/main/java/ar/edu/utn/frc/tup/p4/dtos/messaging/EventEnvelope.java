package ar.edu.utn.frc.tup.p4.dtos.messaging;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.annotation.JsonRawValue;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Sobre comun que envuelve todo mensaje que Accounting publica o consume.
 * Son los seis campos de contratos-kafka v13 (Skill Hub, Tema 11), en su orden,
 * mas organization_id como septimo campo al final, siempre presente.
 * En el cable viajan en snake_case (event_id, event_type, event_version): los
 * nombra el mapper comun, no este DTO.
 * El contenido de payload lo decide el dueno del dominio, no esta capa.
 */
@JsonPropertyOrder({"event_id", "event_type", "event_version", "timestamp", "producer", "payload",
    "organization_id"})
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class EventEnvelope {

    /** Unica version de payload que acepta la plataforma. */
    public static final int EVENT_VERSION = 1;

    /** Identificador unico del mensaje, reusado tal cual en cada reintento. */
    private String eventId;

    /** Tipo del mensaje, que cada listener mapea a un enum propio. */
    private String eventType;

    /**
     * Version del contrato del payload. Entero y siempre 1: la plataforma
     * descarta un mensaje sin version o con otra. Al leer queda null si falta.
     */
    private Integer eventVersion;

    /** Momento de creacion, tomado de la fecha de la fila de outbox. */
    private OffsetDateTime timestamp;

    /** Servicio que produce el mensaje, con el formato tema-XX-service-name. */
    private String producer;

    /**
     * Contenido de negocio como JSON crudo, del dominio que lo publica.
     * JsonRawValue lo embebe tal cual: sin eso Jackson lo serializaria como
     * un string escapado en vez de un objeto anidado, y el contrato que ven
     * los consumidores quedaria mal. MySQL ya valida que sea JSON valido,
     * porque la columna del outbox es de tipo JSON. Al leer, RawJsonDeserializer
     * hace el camino inverso y devuelve el objeto anidado como texto JSON.
     */
    @JsonRawValue
    @JsonDeserialize(using = RawJsonDeserializer.class)
    private String payload;

    // 7.o campo (contratos-kafka v12 y v13): obligatorio en un evento de tenant,
    // igual al header, y null en uno global, que lo lleva igual (no se omite).
    /** Organizacion del mensaje, o null en un evento global. */
    private String organizationId;
}
