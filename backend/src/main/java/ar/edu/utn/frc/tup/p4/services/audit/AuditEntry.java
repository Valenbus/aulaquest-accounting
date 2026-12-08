package ar.edu.utn.frc.tup.p4.services.audit;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Una linea de auditoria con sus valores ya limpios, la misma que sale por
 * accounting.audit, lista para guardarse en audit_entries. Un campo sin valor
 * es null (en la linea sale como "-").
 * @param action accion auditada
 * @param actorType tipo de actor
 * @param actor identificador del actor
 * @param role rol con el que actuo, o null
 * @param accountId cuenta afectada, o null
 * @param reference referencia de negocio, o null
 * @param result como termino
 * @param reason codigo del motivo, o null
 * @param details detalles propios de la accion, en orden; un valor puede ser null
 * @param traceId traceId del MDC al auditar, o null
 * @param requestId requestId del MDC al auditar, o null
 * @param organizationId organizacion del trabajo que armo la linea, o null si es de sistema
 */
// Checkstyle pide un @param por componente, y eso pasa el largo de comentario por defecto de PMD.
@SuppressWarnings("PMD.CommentSize")
public record AuditEntry(String action, AuditActor.Type actorType, String actor, String role, String accountId,
                         String reference, AuditResult result, String reason, Map<String, String> details,
                         String traceId, String requestId, String organizationId) {

    /**
     * Copia los detalles para que la linea no cambie despues de armada.
     * @param action accion auditada
     * @param actorType tipo de actor
     * @param actor identificador del actor
     * @param role rol, o null
     * @param accountId cuenta, o null
     * @param reference referencia, o null
     * @param result resultado
     * @param reason motivo, o null
     * @param details detalles en orden
     * @param traceId traceId, o null
     * @param requestId requestId, o null
     * @param organizationId organizacion del trabajo que armo la linea, o null si es de sistema
     */
    public AuditEntry {
        details = Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }
}
