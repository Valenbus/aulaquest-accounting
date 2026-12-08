package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.Locale;

/** Size of each period of the economy timeline; weeks are ISO weeks (Monday to Sunday). */
public enum EconomyGranularity {
    /** One period per calendar day: {@code 2026-10-21}. */
    DAY,
    /** One period per ISO week: {@code 2026-W43}. */
    WEEK,
    /** One period per calendar month: {@code 2026-10}. */
    MONTH;

    /**
     * Reads the query parameter, case-insensitively.
     * @param value parameter as sent, null for the default
     * @return the granularity, WEEK when absent
     * @throws InvalidHistoryQueryException on an unknown value
     */
    public static EconomyGranularity parse(String value) {
        if (value == null || value.isBlank()) {
            return WEEK;
        }
        String name = value.trim().toUpperCase(Locale.ROOT);
        for (EconomyGranularity granularity : values()) {
            if (granularity.name().equals(name)) {
                return granularity;
            }
        }
        throw new InvalidHistoryQueryException("Granularity must be day, week or month",
                FieldErrorDetail.of("granularity", FieldErrorCode.VALIDATION_INVALID_VALUE));
    }

    /**
     * First day of the period that contains a day.
     * @param day any day
     * @return the day itself, the Monday of its ISO week or the first of its month
     */
    public LocalDate start(LocalDate day) {
        return switch (this) {
            case DAY -> day;
            case WEEK -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case MONTH -> day.withDayOfMonth(1);
        };
    }

    /**
     * First day of the next period.
     * @param start first day of a period
     * @return first day of the following one
     */
    public LocalDate next(LocalDate start) {
        return switch (this) {
            case DAY -> start.plusDays(1);
            case WEEK -> start.plusWeeks(1);
            case MONTH -> start.plusMonths(1);
        };
    }

    /**
     * Label of a period, as the dashboard shows it.
     * @param start first day of the period
     * @return {@code 2026-10-21}, {@code 2026-W43} or {@code 2026-10}
     */
    public String label(LocalDate start) {
        return switch (this) {
            case DAY -> start.toString();
            case WEEK -> String.format(Locale.ROOT, "%d-W%02d",
                    start.get(IsoFields.WEEK_BASED_YEAR), start.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
            case MONTH -> String.format(Locale.ROOT, "%d-%02d", start.getYear(), start.getMonthValue());
        };
    }
}
