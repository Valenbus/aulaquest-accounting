package ar.edu.utn.frc.tup.p4.coins.history;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Query validation rules shared by both history endpoints. */
class LedgerHistoryQueryTest {

    @Test
    void acceptsNominalPagingWithoutWindow() {
        LedgerHistoryQuery query = new LedgerHistoryQuery(0, 20, null, null);
        assertEquals(0, query.page());
        assertEquals(20, query.size());
    }

    @Test
    void rejectsNegativePage() {
        assertThrows(InvalidHistoryQueryException.class, () -> new LedgerHistoryQuery(-1, 20, null, null));
    }

    @Test
    void rejectsZeroSize() {
        assertThrows(InvalidHistoryQueryException.class, () -> new LedgerHistoryQuery(0, 0, null, null));
    }

    @Test
    void rejectsOversizedPage() {
        assertThrows(InvalidHistoryQueryException.class,
                () -> new LedgerHistoryQuery(0, LedgerHistoryQuery.MAX_PAGE_SIZE + 1, null, null));
    }

    @Test
    void acceptsWindowBoundary() {
        Instant from = Instant.parse("2026-09-01T12:00:00Z");
        Instant to = Instant.parse("2026-09-02T12:00:00Z");
        LedgerHistoryQuery query = new LedgerHistoryQuery(1, 30, from, to);
        assertEquals(from, query.from());
        assertEquals(to, query.to());
    }

    @Test
    void rejectsInvertedWindow() {
        Instant from = Instant.parse("2026-09-02T12:00:00Z");
        Instant to = Instant.parse("2026-09-01T12:00:00Z");
        assertThrows(InvalidHistoryQueryException.class, () -> new LedgerHistoryQuery(0, 20, from, to));
    }

    @Test
    void namesTheInvalidParameterWithTheContractCodeAndLimits() {
        Instant same = Instant.parse("2026-09-01T12:00:00Z");

        assertEquals(List.of(FieldErrorDetail.outOfRange("page", 0, null)),
                assertThrows(InvalidHistoryQueryException.class,
                        () -> new LedgerHistoryQuery(-1, 20, null, null)).getFieldErrors());
        assertEquals(List.of(FieldErrorDetail.outOfRange("size", 1, LedgerHistoryQuery.MAX_PAGE_SIZE)),
                assertThrows(InvalidHistoryQueryException.class,
                        () -> new LedgerHistoryQuery(0, 0, null, null)).getFieldErrors());
        assertEquals(List.of(FieldErrorDetail.outOfRange("size", 1, LedgerHistoryQuery.MAX_PAGE_SIZE)),
                assertThrows(InvalidHistoryQueryException.class,
                        () -> new LedgerHistoryQuery(0, 101, null, null)).getFieldErrors());
        assertEquals(List.of(FieldErrorDetail.of("from", FieldErrorCode.ACCOUNTING_TIME_WINDOW_INVALID)),
                assertThrows(InvalidHistoryQueryException.class,
                        () -> new LedgerHistoryQuery(0, 20, same, same)).getFieldErrors());
    }

    @Test
    void rejectsEmptyWindow() {
        Instant same = Instant.parse("2026-09-01T12:00:00Z");
        assertThrows(InvalidHistoryQueryException.class, () -> new LedgerHistoryQuery(0, 20, same, same));
    }
}