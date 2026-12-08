package ar.edu.utn.frc.tup.p4.repositories.messaging;

import ar.edu.utn.frc.tup.p4.entity.messaging.ProcessedEventEntity;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Acceso Spring Data a processed_events. Extiende Repository y no
 * JpaRepository para no heredar save(), que ejecutaria un merge que pisa la
 * fila existente. Consultar antes de insertar deja una carrera entre hilos,
 * e INSERT IGNORE degrada a advertencia cualquier error.
 * El detalle esta en docs/app_doc/persona-8-entrega-a.md.
 */
public interface JpaProcessedEventRepository extends Repository<ProcessedEventEntity, Long> {

    /** Nombre del parametro que transporta el eventId del sobre. */
    String PARAM_EVENT_ID = "eventId";

    /** Nombre del parametro con la organizacion del mensaje. */
    String PARAM_ORGANIZATION_ID = "organizationId";

    /**
     * Registra el mensaje si no estaba, sin lanzar excepcion ante duplicado.
     * @param organizationId organizacion del mensaje
     * @param eventId eventId del sobre
     * @param eventType eventType del sobre
     * @param sourceService producer del sobre
     * @return 1 si inserto, 0 si ya existia
     */
    @Modifying
    @Query(value = "INSERT INTO processed_events ("
            + "organization_id, event_id, event_type, source_service, processed_at, "
            + "created_user, created_datetime, "
            + "last_updated_user, last_updated_datetime, is_active) "
            + "VALUES (:organizationId, :eventId, :eventType, :sourceService, NOW(6), "
            + "'" + SystemActor.SYSTEM_USER_ID + "', NOW(6), "
            + "'" + SystemActor.SYSTEM_USER_ID + "', NOW(6), TRUE) "
            + "ON DUPLICATE KEY UPDATE event_id = event_id",
            nativeQuery = true)
    int registerIfAbsent(@Param(PARAM_ORGANIZATION_ID) String organizationId,
                         @Param(PARAM_EVENT_ID) String eventId,
                         @Param("eventType") String eventType,
                         @Param("sourceService") String sourceService);

    /**
     * Guarda la respuesta de un comando ya registrado.
     * @param organizationId organizacion del mensaje
     * @param eventId eventId del sobre
     * @param resultPayload respuesta a reenviar, JSON crudo
     * @return filas actualizadas, 0 si el mensaje nunca se registro
     */
    @Modifying
    @Query(value = "UPDATE processed_events SET result_payload = :resultPayload, "
            + "last_updated_user = '" + SystemActor.SYSTEM_USER_ID + "', "
            + "last_updated_datetime = NOW(6) "
            + "WHERE organization_id <=> :organizationId AND event_id = :eventId",
            nativeQuery = true)
    int saveResultPayload(@Param(PARAM_ORGANIZATION_ID) String organizationId,
                          @Param(PARAM_EVENT_ID) String eventId,
                          @Param("resultPayload") String resultPayload);

    /**
     * Lee la respuesta ya producida para un mensaje.
     * @param organizationId organizacion del mensaje
     * @param eventId eventId del sobre
     * @return la respuesta guardada, o vacio si no guardo ninguna
     */
    @Query(value = "SELECT result_payload FROM processed_events "
            + "WHERE organization_id <=> :organizationId AND event_id = :eventId",
            nativeQuery = true)
    Optional<String> findResultPayload(@Param(PARAM_ORGANIZATION_ID) String organizationId,
                                       @Param(PARAM_EVENT_ID) String eventId);
}
