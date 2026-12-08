package ar.edu.utn.frc.tup.p4.services.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailPage;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailQuery;

/**
 * Consulta de las lineas de auditoria de la cuenta de un alumno en una
 * cohorte, leidas de audit_entries. Una cuenta inexistente es un error,
 * igual que en los historiales.
 */
public interface AuditTrailService {

    /**
     * Lineas de auditoria de un alumno explicito. El endpoint lo restringe a
     * ADMIN y cada consulta deja su propia linea AUDIT_TRAIL_QUERY.
     * @param studentId alumno externo
     * @param courseCohortId cohorte externa
     * @param query paginado y ventana validados
     * @return una pagina de lineas; sin cuenta, AccountNotFoundException
     */
    AuditTrailPage adminTrail(String studentId, String courseCohortId, AuditTrailQuery query);
}
