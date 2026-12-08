package ar.edu.utn.frc.tup.p4.dtos.audit;

import java.util.Objects;

/**
 * Lo que ocupa una tabla de auditoria (una espejo <tabla>_audit o
 * audit_entries) en la ultima medicion.
 * @param table nombre de la tabla, tal como esta en el esquema
 * @param rows filas exactas (COUNT(*))
 * @param bytes datos mas indices, segun information_schema (aproximado)
 */
public record AuditTableSize(String table, long rows, long bytes) {

    /**
     * Valida la medicion.
     * @param table nombre de la tabla
     * @param rows filas
     * @param bytes bytes
     */
    public AuditTableSize {
        Objects.requireNonNull(table, "table");
        if (rows < 0 || bytes < 0) {
            throw new IllegalArgumentException("Audit table size cannot be negative");
        }
    }
}
