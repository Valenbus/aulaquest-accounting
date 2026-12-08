package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyGranularity;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyWindow;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EconomyQueryParametersTest {

    @Test
    void theGranularityIsReadCaseInsensitivelyAndDefaultsToWeek() {
        assertEquals(EconomyGranularity.WEEK, EconomyGranularity.parse(null));
        assertEquals(EconomyGranularity.WEEK, EconomyGranularity.parse(" "));
        assertEquals(EconomyGranularity.DAY, EconomyGranularity.parse("day"));
        assertEquals(EconomyGranularity.MONTH, EconomyGranularity.parse("Month"));
        assertThrows(InvalidHistoryQueryException.class, () -> EconomyGranularity.parse("year"));
    }

    @Test
    void anIsoWeekAcrossTheYearKeepsItsWeekBasedYear() {
        LocalDate thursday = LocalDate.of(2026, 12, 31);

        assertEquals(LocalDate.of(2026, 12, 28), EconomyGranularity.WEEK.start(thursday));
        assertEquals("2026-W53", EconomyGranularity.WEEK.label(EconomyGranularity.WEEK.start(thursday)));
        assertEquals("2027-W01", EconomyGranularity.WEEK.label(LocalDate.of(2027, 1, 4)));
    }

    @Test
    void anInvertedOrEmptyWindowIsRejected() {
        Instant at = Instant.parse("2026-10-01T00:00:00Z");

        assertThrows(InvalidHistoryQueryException.class, () -> new EconomyWindow(at, at));
        assertThrows(InvalidHistoryQueryException.class, () -> new EconomyWindow(at.plusSeconds(1), at));
        assertEquals(at, new EconomyWindow(at, null).from());
    }
}
