package ar.edu.utn.frc.tup.p4.services.lives;

import ar.edu.utn.frc.tup.p4.dtos.lives.LivesHistoryPage;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesHistoryQuery;

/**
 * Historial de movimientos de vidas de un alumno en una cohorte
 * (LivesLedgerQueryService.getLedgerForAccount del modelo). Una cuenta
 * inexistente es un error, igual que en monedas: una pagina vacia significa
 * que la cuenta existe y no tiene movimientos en la ventana.
 */
public interface LivesHistoryService {

    /**
     * Historial del alumno autenticado: el studentId sale de la identidad
     * verificada, nunca de un parametro del cliente.
     * @param courseCohortId cohorte externa
     * @param query paginado y ventana validados
     * @return una pagina de movimientos; sin cuenta todavia, un 404 de provision
     */
    LivesHistoryPage currentStudentHistory(String courseCohortId, LivesHistoryQuery query);

    /**
     * Historial de un alumno explicito. El endpoint lo restringe a ADMIN y cada
     * consulta queda en el log de auditoria con el actor que la hizo.
     * @param studentId alumno externo
     * @param courseCohortId cohorte externa
     * @param query paginado y ventana validados
     * @return una pagina de movimientos; sin cuenta, AccountNotFoundException
     */
    LivesHistoryPage adminHistory(String studentId, String courseCohortId, LivesHistoryQuery query);
}
