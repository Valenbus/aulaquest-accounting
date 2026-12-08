package ar.edu.utn.frc.tup.p4.entity.inventory;

/**
 * Item effects Motor applies with a purchased factor (tpi-accounting#439).
 * Read from item_effect, never from item_type, with the exact text Mercado
 * sends. Such an item needs its multiplier to enter a challenge.
 */
public enum BoostEffect {
    /** Multiplies the XP of the attempt. */
    BOOST_XP,
    /** Multiplies the coins of the attempt. */
    BOOST_COINS;

    /**
     * Whether the effect is a boost, by its exact text.
     * @param effect denormalized item effect, maybe null
     * @return true for BOOST_XP or BOOST_COINS
     */
    public static boolean isBoost(String effect) {
        for (BoostEffect boost : values()) {
            if (boost.name().equals(effect)) {
                return true;
            }
        }
        return false;
    }
}
