package ar.edu.utn.frc.tup.p4.services.messaging;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Datos de un evento de salida, tal como los escribe el dominio que lo publica.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class OutboxMessage {

    /** Identificador con el que se publicara, reusado en cada reintento. */
    private String eventId;

    /** Clave de ruteo que resuelve el topico destino. */
    private String aggregateType;

    /** Identificador del agregado al que se refiere el evento. */
    private String aggregateId;

    /** Key del mensaje de Kafka, con la forma studentId:courseId. */
    private String partitionKey;

    /** Tipo del evento que se publica. */
    private String eventType;

    /** Contenido de negocio como JSON crudo, del dominio que lo publica. */
    private String payload;
}
