package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailEntryView;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Lecturas de audit_entries por cuenta, para la consulta de ADMIN. Siempre
 * acotadas a una cuenta, que ya es un alumno en un curso.
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por parametro: el javadoc supera 6 lineas
public interface AuditEntryReader {

    /**
     * Una pagina de las lineas de la cuenta, de la mas nueva a la mas vieja.
     * @param accountId cuenta (el id de student_accounts)
     * @param from limite inferior inclusivo, o null
     * @param to limite superior exclusivo, o null
     * @param page numero de pagina, desde cero
     * @param size tamano de pagina
     * @return las lineas de la pagina
     */
    List<AuditTrailEntryView> findAccountPage(UUID accountId, ZonedDateTime from, ZonedDateTime to,
                                              int page, int size);

    /**
     * Cuantas lineas de la cuenta cumplen la ventana.
     * @param accountId cuenta
     * @param from limite inferior inclusivo, o null
     * @param to limite superior exclusivo, o null
     * @return el total
     */
    long countAccountEntries(UUID accountId, ZonedDateTime from, ZonedDateTime to);
}
