package ar.edu.utn.frc.tup.p4.dtos.audit;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.audit.InvalidAuditTrailQueryException;
import java.time.ZonedDateTime;

/**
 * Paginado y ventana temporal de la consulta de auditoria, con los mismos
 * criterios que los historiales de monedas y de vidas: from inclusivo, to
 * exclusivo y ventana no vacia.
 * @param page numero de pagina, desde cero
 * @param size tamano de pagina, entre 1 y MAX_PAGE_SIZE
 * @param from limite inferior inclusivo, o null para no filtrar
 * @param to limite superior exclusivo, o null para no filtrar
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por componente: el javadoc supera 6 lineas
public record AuditTrailQuery(int page, int size, ZonedDateTime from, ZonedDateTime to) {

    /** Tamano maximo de pagina, el mismo de los historiales. */
    public static final int MAX_PAGE_SIZE = 100;

    /**
     * Valida el paginado y la ventana.
     * @param page numero de pagina, desde cero
     * @param size tamano de pagina
     * @param from limite inferior inclusivo, o null
     * @param to limite superior exclusivo, o null
     * @throws InvalidAuditTrailQueryException si la pagina, el tamano o la ventana son invalidos
     */
    public AuditTrailQuery {
        if (page < 0) {
            throw new InvalidAuditTrailQueryException("Page cannot be negative",
                    FieldErrorDetail.outOfRange("page", 0, null));
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidAuditTrailQueryException("Page size must be between 1 and " + MAX_PAGE_SIZE,
                    FieldErrorDetail.outOfRange("size", 1, MAX_PAGE_SIZE));
        }
        if (from != null && to != null && !from.isBefore(to)) {
            throw new InvalidAuditTrailQueryException("Time window is inverted or empty",
                    FieldErrorDetail.of("from", FieldErrorCode.ACCOUNTING_TIME_WINDOW_INVALID));
        }
    }
}
