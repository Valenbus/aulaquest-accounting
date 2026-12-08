package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTableSize;
import java.util.List;

/**
 * Mide las tablas de auditoria del esquema (B2): las espejo <tabla>_audit y
 * audit_entries. Es la medicion de la politica de retencion de
 * docs/observability/audit.md; no borra nada. La lista y cada medicion van
 * por separado para que una tabla que falla no deje sin medir a las demas.
 */
public interface AuditTableSizeReader {

    /**
     * Las tablas de auditoria del esquema actual.
     * @return sus nombres, ordenados
     */
    List<String> tables();

    /**
     * Mide una tabla de auditoria.
     * @param table una de las que devuelve {@link #tables()}
     * @return su medicion
     */
    AuditTableSize measure(String table);
}
