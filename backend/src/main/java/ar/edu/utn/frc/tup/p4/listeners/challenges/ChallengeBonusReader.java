package ar.edu.utn.frc.tup.p4.listeners.challenges;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;

/**
 * Reads resources.bonuses of a closure (#585): the optional part of the coins
 * that came from bonuses. It never rejects. An array of objects with a valid
 * "coins" of zero or more is added up. Anything else is no bonuses, flagged
 * as unreadable.
 */
final class ChallengeBonusReader {

    /** Absent: no bonuses and nothing unreadable. */
    static final Bonuses NONE = new Bonuses(BigDecimal.ZERO, false);

    /** Name of the field of each bonus with its coins. */
    private static final String COINS = "coins";

    private ChallengeBonusReader() {
    }

    /**
     * What was read.
     * @param coins sum of the coins of every bonus, zero when absent or unreadable
     * @param unreadable whether the field came but could not be read
     */
    record Bonuses(BigDecimal coins, boolean unreadable) {
    }

    /**
     * Reads the breakdown.
     * @param node value of resources.bonuses, may be null
     * @return the sum of the bonuses; unreadable if any element is wrong
     */
    static Bonuses read(JsonNode node) {
        if (node == null || node.isNull()) {
            return NONE;
        }
        if (!node.isArray()) {
            return unreadable();
        }
        BigDecimal total = BigDecimal.ZERO;
        for (JsonNode bonus : node) {
            BigDecimal coins = bonus.isObject() && bonus.hasNonNull(COINS)
                    ? ChallengeCoinsReader.valid(bonus.get(COINS)) : null;
            if (coins == null || coins.signum() < 0) {
                return unreadable();
            }
            total = total.add(coins);
        }
        return new Bonuses(total, false);
    }

    private static Bonuses unreadable() {
        return new Bonuses(BigDecimal.ZERO, true);
    }
}
