package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.services.audit.AuditRetentionTables;

/**
 * Borra las filas de auditoria de una cohorte vencida (B2, retencion). Es,
 * junto con la limpieza del outbox, el unico borrado fisico del servicio
 * (CLAUDE.md, "Normas de la catedra - Base de datos"). Solo toca las tablas de
 * AuditRetentionTables.COVERED y nunca una tabla de negocio.
 */
public interface AuditRetentionPurger {

    /**
     * Borra una tanda de la cohorte, en una transaccion propia y corta.
     * @param table una tabla de AuditRetentionTables.COVERED
     * @param organizationId la organizacion dueña de la cohorte
     * @param courseCohortId la cohorte vencida
     * @param batchSize maximo de filas de esta tanda
     * @return cuantas filas borro; menos que batchSize quiere decir que no quedan
     */
    int purgeBatch(AuditRetentionTables.Table table, String organizationId, String courseCohortId, int batchSize);

    /**
     * Cuenta las filas de la cohorte en una tabla, sin borrar nada.
     * @param table una tabla de AuditRetentionTables.COVERED
     * @param organizationId la organizacion dueña de la cohorte
     * @param courseCohortId la cohorte
     * @return cuantas filas tiene
     */
    long count(AuditRetentionTables.Table table, String organizationId, String courseCohortId);
}
