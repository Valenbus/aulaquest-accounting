package ar.edu.utn.frc.tup.p4.repositories.messaging;

import ar.edu.utn.frc.tup.p4.entity.messaging.OutboxEventEntity;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Acceso Spring Data a outbox_events.
 * La tabla es privada de Accounting y el relay es su unico lector.
 */
@SuppressWarnings("PMD.CommentSize") // rearmOrReinsert documenta siete parametros y tres resultados
public interface JpaOutboxEventRepository extends JpaRepository<OutboxEventEntity, Long> {

    /**
     * Cuenta las filas que todavia no salieron al bus.
     * @return filas con published_at NULL
     */
    long countByPublishedAtIsNull();

    /**
     * Segundos que lleva esperando la fila sin publicar mas vieja, desde que
     * quedo pendiente (pending_since_datetime, MSG-08): un reenvio conserva su
     * created_datetime, y otro UPDATE no reinicia el reloj. Se calcula
     * en MySQL, contra UTC_TIMESTAMP(), en una sola consulta: no trae la fila.
     * @return la antiguedad en segundos, o null si no hay pendientes
     */
    @Query(value = "SELECT TIMESTAMPDIFF(SECOND, MIN(pending_since_datetime), UTC_TIMESTAMP()) "
            + "FROM outbox_events WHERE published_at IS NULL", nativeQuery = true)
    Long findOldestPendingAgeSeconds();

    /**
     * Trae la proxima pagina de filas sin publicar posteriores a un id, en
     * orden de publicacion. El orden lo da el id autoincremental, no la
     * fecha: dos filas de la misma transaccion pueden empatar al microsegundo.
     * @param afterId ultimo id ya recorrido en esta corrida (0 al empezar)
     * @param pageable limita el tamano de la pagina
     * @return las filas pendientes, de la mas vieja a la mas nueva
     */
    @Query("SELECT o FROM OutboxEventEntity o WHERE o.publishedAt IS NULL AND o.id > :afterId ORDER BY o.id")
    List<OutboxEventEntity> findPendingAfter(@Param("afterId") long afterId, Pageable pageable);

    /**
     * Igual que findPendingAfter, pero sin las claves que la corrida ya
     * freno: sus filas no pueden salir y no tienen que ocupar la pagina.
     * @param afterId ultimo id ya recorrido en esta corrida
     * @param blockedKeys claves frenadas, nunca vacia
     * @param pageable limita el tamano de la pagina
     * @return las filas pendientes de las demas claves, en orden
     */
    @Query("SELECT o FROM OutboxEventEntity o WHERE o.publishedAt IS NULL AND o.id > :afterId "
            + "AND o.partitionKey NOT IN :blockedKeys ORDER BY o.id")
    List<OutboxEventEntity> findPendingAfterExcluding(@Param("afterId") long afterId,
                                                      @Param("blockedKeys") Collection<String> blockedKeys,
                                                      Pageable pageable);

    /**
     * De estas filas, las que siguen pendientes. El relay la usa para soltar la
     * clave de una fila frenada en cuanto deja de estar pendiente.
     * @param ids filas frenadas por el relay, nunca vacia
     * @return los ids que siguen sin publicar
     */
    @Query("SELECT o.id FROM OutboxEventEntity o WHERE o.publishedAt IS NULL AND o.id IN :ids")
    List<Long> findPendingIds(@Param("ids") Collection<Long> ids);

    /**
     * Marca las filas como publicadas, solo las que seguian pendientes.
     * @param ids filas que el broker confirmo, nunca vacia
     * @param publishedAt instante en que el broker confirmo
     * @return cuantas marco: una que otra corrida ya marco no cuenta
     */
    @Modifying
    @Query("UPDATE OutboxEventEntity o SET o.publishedAt = :publishedAt, "
            + "o.lastUpdatedUser = '" + SystemActor.SYSTEM_USER_ID + "' "
            + "WHERE o.id IN :ids AND o.publishedAt IS NULL")
    int markPublished(@Param("ids") Collection<Long> ids, @Param("publishedAt") Instant publishedAt);

    /**
     * Borra las filas ya publicadas antes del umbral. Nunca toca una pendiente.
     * Es el unico borrado fisico del servicio: el outbox es un buzon de salida
     * transitorio, no el registro permanente de negocio.
     * Borra una tanda: como mucho {@code limit} filas, las mas viejas primero.
     * @param threshold instante limite
     * @param limit filas por tanda, al menos una
     * @return cantidad de filas borradas
     */
    // Nativa porque JPQL no tiene LIMIT en un DELETE. El ORDER BY sigue el indice
    // idx_outbox_events_published_id y deja la tanda determinista.
    @Modifying
    @Query(value = "DELETE FROM outbox_events WHERE published_at IS NOT NULL AND published_at < :threshold "
            + "ORDER BY published_at, id LIMIT :limit", nativeQuery = true)
    int deletePublishedBefore(@Param("threshold") Instant threshold, @Param("limit") int limit);

    /**
     * Vuelve a dejar pendiente una respuesta ya escrita, con su mismo eventId.
     * Si la fila sigue en la tabla, pone published_at en NULL y conserva el
     * resto, salvo la traza (ver el comentario de la consulta). Si la limpieza
     * ya la borro, la reinserta. Una sola sentencia: dos reenvios simultaneos
     * no chocan. Con useAffectedRows: 1 reinserto, 2 rearmo, 0 ya pendiente.
     * @param row la respuesta a reenviar: eventId, organizacion, ruteo, key, tipo, contenido y la
     *            traza de la entrega que pide el reenvio (o null)
     * @return filas afectadas segun MySQL
     */
    // La traza nueva solo pisa a la vieja si la fila ya se habia publicado: el
    // reenvio lo causa esta entrega. Si sigue pendiente, la publicacion la causa
    // el pedido original y la fila queda igual (devuelve 0). Va antes que
    // published_at porque MySQL evalua las asignaciones de izquierda a derecha.
    @Modifying
    @Query(value = "INSERT INTO outbox_events ("
            + "event_id, organization_id, aggregate_type, aggregate_id, partition_key, event_type, payload, "
            + "traceparent, "
            + "published_at, created_user, last_updated_user, is_active) "
            + "VALUES (:#{#row.eventId}, :#{#row.organizationId}, :#{#row.aggregateType}, :#{#row.aggregateId}, "
            + ":#{#row.partitionKey}, :#{#row.eventType}, :#{#row.payload}, "
            + ":#{#row.traceparent}, NULL, '" + SystemActor.SYSTEM_USER_ID + "', '" + SystemActor.SYSTEM_USER_ID
            + "', TRUE) "
            + "ON DUPLICATE KEY UPDATE "
            + "traceparent = IF(published_at IS NULL, traceparent, COALESCE(:#{#row.traceparent}, traceparent)), "
            + "pending_since_datetime = IF(published_at IS NULL, pending_since_datetime, UTC_TIMESTAMP(6)), "
            + "published_at = NULL, "
            + "last_updated_user = '" + SystemActor.SYSTEM_USER_ID + "'",
            nativeQuery = true)
    int rearmOrReinsert(@Param("row") OutboxEventEntity row);
}
