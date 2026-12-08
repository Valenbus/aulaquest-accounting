package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesFilter;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesQuery;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOperation;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;
import org.junit.jupiter.api.Test;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CoinGrantEntriesQueryTest {
    private static final String PERSON = "8A2F6C1E-0000-4000-8000-000000000001";

    @Test
    void readsEveryFilterAndKeepsThePersonInItsCanonicalText() {
        CoinGrantEntriesQuery query = CoinGrantEntriesQuery.of(1, 10, null, null,
                new CoinGrantEntriesFilter(" cohort ", PERSON, "student", "debit", true));

        assertEquals("cohort", query.courseId());
        assertEquals(PERSON.toLowerCase(java.util.Locale.ROOT), query.requestedBy());
        assertEquals("student", query.studentId());
        assertEquals(CoinGrantOperation.DEBIT, query.operation());
        assertEquals(Boolean.TRUE, query.voided());
    }

    @Test
    void everyFilterIsOptional() {
        CoinGrantEntriesQuery query = CoinGrantEntriesQuery.of(0, 10, null, null, CoinGrantEntriesFilter.NONE);

        assertNull(query.courseId());
        assertNull(query.requestedBy());
        assertNull(query.operation());
        assertNull(query.voided());
    }

    @Test
    void refusesAnInvalidValue() {
        assertThrows(InvalidHistoryQueryException.class,
                () -> CoinGrantEntriesQuery.of(0, 10, null, null, filter(null, "not-a-uuid", null)));
        assertThrows(InvalidHistoryQueryException.class,
                () -> CoinGrantEntriesQuery.of(0, 10, null, null, filter(null, null, "REFUND")));
        assertThrows(InvalidHistoryQueryException.class,
                () -> CoinGrantEntriesQuery.of(0, 10, null, null, filter(" ", null, null)));
    }

    @Test
    void refusesAPageOverTheMaximumAndAnInvertedWindow() {
        ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
        assertThrows(InvalidHistoryQueryException.class,
                () -> CoinGrantEntriesQuery.of(0, 101, null, null, CoinGrantEntriesFilter.NONE));
        assertThrows(InvalidHistoryQueryException.class,
                () -> CoinGrantEntriesQuery.of(0, 10, now, now.minusDays(1), CoinGrantEntriesFilter.NONE));
    }

    private static CoinGrantEntriesFilter filter(String course, String person, String operation) {
        return new CoinGrantEntriesFilter(course, person, null, operation, null);
    }
}
