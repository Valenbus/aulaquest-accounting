package ar.edu.utn.frc.tup.p4.dtos.audit;

import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * Una linea de auditoria de la cuenta, tal como quedo en audit_entries: los
 * mismos valores que la linea del log accounting.audit.
 * @param id identificador de la fila
 * @param action accion auditada, por ejemplo COINS_REVERSAL
 * @param actorType USER, SERVICE o SYSTEM
 * @param actor X-User-Id, X-Service-Id, producer del evento o el usuario de sistema
 * @param actorRole rol con el que actuo, o null
 * @param reference sobre que se actuo (asiento, hold, orden, evento), o null
 * @param result como termino
 * @param reason codigo del motivo, o null
 * @param details detalles propios de la accion; un valor puede ser null. El
 *     orden de las claves no es el de la linea: MySQL lo normaliza al guardarlo
 * @param traceId traza del pedido o del evento, para buscar sus logs, o null
 * @param requestId X-Request-Id del pedido, o null
 * @param createdDatetime cuando quedo registrada, en UTC
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por componente: el javadoc supera 6 lineas
public record AuditTrailEntryView(
        UUID id,
        String action,
        @JsonProperty("actor_type") AuditActor.Type actorType,
        String actor,
        @JsonProperty("actor_role") String actorRole,
        String reference,
        AuditResult result,
        String reason,
        Map<String, String> details,
        @JsonProperty("trace_id") String traceId,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("created_datetime") ZonedDateTime createdDatetime) {
}
