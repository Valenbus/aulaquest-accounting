package ar.edu.utn.frc.tup.p4.dtos.lives;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.lives.InvalidLivesHistoryQueryException;
import ar.edu.utn.frc.tup.p4.repositories.lives.JpaLivesLedgerRepository;
import java.time.ZonedDateTime;

/**
 * Paginado y ventana temporal del historial de vidas, con los mismos criterios
 * que el historial de monedas: from inclusivo, to exclusivo y ventana no vacia.
 * @param page numero de pagina, desde cero
 * @param size tamano de pagina, entre 1 y JpaLivesLedgerRepository.MAX_PAGE_SIZE
 * @param from limite inferior inclusivo, o null para no filtrar
 * @param to limite superior exclusivo, o null para no filtrar
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por componente: el javadoc supera 6 lineas
public record LivesHistoryQuery(int page, int size, ZonedDateTime from, ZonedDateTime to) {

    /**
     * Valida el paginado y la ventana.
     * @param page numero de pagina, desde cero
     * @param size tamano de pagina
     * @param from limite inferior inclusivo, o null
     * @param to limite superior exclusivo, o null
     * @throws InvalidLivesHistoryQueryException si la pagina, el tamano o la ventana son invalidos
     */
    public LivesHistoryQuery {
        if (page < 0) {
            throw new InvalidLivesHistoryQueryException("Page cannot be negative",
                    FieldErrorDetail.outOfRange("page", 0, null));
        }
        if (size < 1 || size > JpaLivesLedgerRepository.MAX_PAGE_SIZE) {
            throw new InvalidLivesHistoryQueryException(
                    "Page size must be between 1 and " + JpaLivesLedgerRepository.MAX_PAGE_SIZE,
                    FieldErrorDetail.outOfRange("size", 1, JpaLivesLedgerRepository.MAX_PAGE_SIZE));
        }
        if (from != null && to != null && !from.isBefore(to)) {
            throw new InvalidLivesHistoryQueryException("Time window is inverted or empty",
                    FieldErrorDetail.of("from", FieldErrorCode.ACCOUNTING_TIME_WINDOW_INVALID));
        }
    }
}
