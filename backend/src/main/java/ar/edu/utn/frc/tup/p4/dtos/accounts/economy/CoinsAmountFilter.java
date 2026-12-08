package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Coins filters of the movements of a cohort: the side of the ledger and the bounds of the amount,
 * compared in absolute value. By entry they apply to the coins entry; with whole transactions, to
 * the net coins of the transaction (decision D1 of docs/plan-paginacion-servidor.md). A movement
 * without coins never passes an active filter: it has no amount to compare.
 * @param direction side of the ledger; null for both
 * @param minAmount inclusive lower bound of the absolute amount; null when open
 * @param maxAmount inclusive upper bound of the absolute amount; null when open
 */
public record CoinsAmountFilter(CoinsDirection direction, BigDecimal minAmount, BigDecimal maxAmount) {

    /** No coins filter: every movement passes. */
    public static final CoinsAmountFilter NONE = new CoinsAmountFilter(null, null, null);

    /** Largest amount a coins entry can hold: the DECIMAL(12,2) of the ledger. */
    public static final BigDecimal LARGEST_AMOUNT = new BigDecimal("9999999999.99");

    /** An amount as text: an optional sign, digits and an optional decimal part. */
    private static final Pattern AMOUNT_TEXT = Pattern.compile("[-+]?\\d{1,20}(\\.\\d{1,20})?");

    /** Name of the direction parameter, as validation errors name it. */
    public static final String DIRECTION = "direction";
    /** Name of the lower bound parameter. */
    public static final String MIN_AMOUNT = "min_amount";
    /** Name of the upper bound parameter. */
    public static final String MAX_AMOUNT = "max_amount";

    /**
     * Validates the bounds: neither is negative and the lower one is not above the upper one.
     * @throws InvalidHistoryQueryException on an invalid bound
     */
    public CoinsAmountFilter {
        requireNotNegative(minAmount, MIN_AMOUNT);
        requireNotNegative(maxAmount, MAX_AMOUNT);
        if (minAmount != null && maxAmount != null && minAmount.compareTo(maxAmount) > 0) {
            throw new InvalidHistoryQueryException("min_amount is above max_amount",
                    FieldErrorDetail.of(MIN_AMOUNT, FieldErrorCode.VALIDATION_OUT_OF_RANGE));
        }
    }

    /**
     * Filter from the request parameters.
     * @param direction {@code credit} or {@code debit}, any case; null or blank for both
     * @param minAmount lower bound as text; null or blank when open
     * @param maxAmount upper bound as text; null or blank when open
     * @return the filter, {@link #NONE} when nothing was asked for
     * @throws InvalidHistoryQueryException on an unknown direction or an amount that is not a number
     */
    public static CoinsAmountFilter of(String direction, String minAmount, String maxAmount) {
        CoinsAmountFilter filter = new CoinsAmountFilter(parseDirection(direction), parseAmount(minAmount, MIN_AMOUNT),
                parseAmount(maxAmount, MAX_AMOUNT));
        return filter.isActive() ? filter : NONE;
    }

    /**
     * Whether any coins filter was asked for.
     * @return true when a direction or a bound is set
     */
    public boolean isActive() {
        return direction != null || minAmount != null || maxAmount != null;
    }

    private static CoinsDirection parseDirection(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String name = value.trim().toUpperCase(Locale.ROOT);
        for (CoinsDirection candidate : CoinsDirection.values()) {
            if (candidate.name().equals(name)) {
                return candidate;
            }
        }
        throw invalid(DIRECTION);
    }

    private static BigDecimal parseAmount(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        // A plain decimal, never an exponent: "1e20" would be a number far out of any amount.
        if (!AMOUNT_TEXT.matcher(text).matches()) {
            throw invalid(field);
        }
        return new BigDecimal(text);
    }

    private static void requireNotNegative(BigDecimal amount, String field) {
        if (amount != null && (amount.signum() < 0 || amount.compareTo(LARGEST_AMOUNT) > 0)) {
            throw new InvalidHistoryQueryException(field + " is out of range",
                    FieldErrorDetail.outOfRange(field, 0, LARGEST_AMOUNT));
        }
    }

    private static InvalidHistoryQueryException invalid(String field) {
        return new InvalidHistoryQueryException("Unknown or invalid value of " + field,
                FieldErrorDetail.of(field, FieldErrorCode.VALIDATION_INVALID_VALUE));
    }
}
