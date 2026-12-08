package ar.edu.utn.frc.tup.p4.services.audit;

/**
 * Guarda las lineas de auditoria en audit_entries. Solo lo usa AuditLogger,
 * que decide en que transaccion va cada una (docs/observability/audit.md).
 * Existe solo con app.audit.store.enabled=true; sin el, la auditoria sale
 * unicamente por el log.
 */
public interface AuditEntryStore {

    /**
     * Guarda la linea en la transaccion abierta: si se revierte, la linea
     * tambien. Sin transaccion, se confirma sola.
     * @param entry la linea
     */
    void insert(AuditEntry entry);

    /**
     * Guarda la linea en una transaccion propia, que queda confirmada aunque
     * la del llamador se revierta.
     * @param entry la linea
     */
    void insertApart(AuditEntry entry);
}
