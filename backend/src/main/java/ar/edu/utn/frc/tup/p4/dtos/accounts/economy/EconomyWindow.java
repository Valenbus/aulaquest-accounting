package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;

import java.time.Instant;
import java.time.ZonedDateTime;

/**
 * Time window over the ledgers of a cohort, with the same bounds as the movement histories.
 * @param from inclusive lower bound, null when not filtered
 * @param to exclusive upper bound, null when not filtered
 */
public record EconomyWindow(Instant from, Instant to) {

    /**
     * Rejects an inverted or empty window.
     * @param from inclusive lower bound, null when not filtered
     * @param to exclusive upper bound, null when not filtered
     * @throws InvalidHistoryQueryException when from is not before to
     */
    public EconomyWindow {
        if (from != null && to != null && !from.isBefore(to)) {
            throw new InvalidHistoryQueryException("Time window is inverted or empty",
                    FieldErrorDetail.of("from", FieldErrorCode.ACCOUNTING_TIME_WINDOW_INVALID));
        }
    }

    /**
     * Window from the query parameters of an economy endpoint.
     * @param from inclusive lower bound, null when not filtered
     * @param to exclusive upper bound, null when not filtered
     * @return the window
     * @throws InvalidHistoryQueryException when from is not before to
     */
    public static EconomyWindow of(ZonedDateTime from, ZonedDateTime to) {
        return new EconomyWindow(from == null ? null : from.toInstant(), to == null ? null : to.toInstant());
    }
}
