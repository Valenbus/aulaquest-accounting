package ar.edu.utn.frc.tup.p4.listeners.challenges;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.List;

/**
 * Reads resources.coins of a closure of Motor. Only an approved NORMAL or LLM
 * checks the shape of the amount, so only there a bad one is an invalid field. In
 * any other case it can not reject: it is handed over if it is readable and
 * is zero if not.
 */
final class ChallengeCoinsReader {

    /** Invalid field: the amount of coins. */
    static final String RESOURCES_COINS = "resources.coins";

    /** Biggest absolute amount: total_balance is DECIMAL(12,2). */
    static final BigDecimal MAX_COINS = new BigDecimal("9999999999.99");

    /** Decimals accepted in an amount. */
    static final int COINS_SCALE = 2;

    /** Integer digits of {@link #MAX_COINS}, used to cut absurd exponents. */
    private static final int MAX_INTEGER_DIGITS = 10;

    private ChallengeCoinsReader() {
    }

    /**
     * Reads the amount of an attempt that settles.
     * @param node value of resources.coins, may be null
     * @param approved whether the attempt was approved
     * @param invalid invalid fields, receives resources.coins if it is bad
     * @return the amount; null if an approved attempt carries no amount
     *         (absent or JSON null), zero if not approved or not readable
     */
    static BigDecimal read(JsonNode node, boolean approved, List<String> invalid) {
        if (!approved) {
            return lenient(node);
        }
        if (node == null || node.isNull()) {
            // Null is not zero: zero is a valid amount, absent is not.
            return null;
        }
        BigDecimal coins = valid(node);
        if (coins == null) {
            invalid.add(RESOURCES_COINS);
            return BigDecimal.ZERO;
        }
        return coins;
    }

    /**
     * Reads an amount that decides nothing.
     * @param node value of resources.coins, may be null
     * @return the amount if it is readable, zero otherwise
     */
    static BigDecimal lenient(JsonNode node) {
        BigDecimal coins = node == null || node.isNull() ? null : valid(node);
        return coins == null ? BigDecimal.ZERO : coins;
    }

    // A JSON number with at most 2 decimals once the trailing zeros are gone
    // and no more than 9999999999.99 in absolute value, or null. The size of
    // the exponent is checked before comparing: 1E+1000000000 must not be
    // operated with.
    static BigDecimal valid(JsonNode node) {
        if (!node.isNumber()) {
            return null;
        }
        // Known limit: the shared mapper reads decimals as double, so a number
        // with more than 15 to 17 digits arrives rounded: 1.00000000000000001
        // is 1.0 and is accepted. Valid amounts are exact.
        BigDecimal number;
        try {
            number = node.decimalValue();
        } catch (NumberFormatException e) {
            return null;
        }
        if (number.signum() == 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal plain = number.stripTrailingZeros();
        boolean tooPrecise = plain.scale() > COINS_SCALE;
        // long: a scale near the limit of int must not wrap around.
        boolean tooBig = (long) plain.precision() - plain.scale() > MAX_INTEGER_DIGITS;
        if (tooPrecise || tooBig || plain.abs().compareTo(MAX_COINS) > 0) {
            return null;
        }
        return plain.setScale(COINS_SCALE);
    }
}
