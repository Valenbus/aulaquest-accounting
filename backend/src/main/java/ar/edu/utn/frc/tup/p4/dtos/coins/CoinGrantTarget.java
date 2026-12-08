package ar.edu.utn.frc.tup.p4.dtos.coins;

/** How the recipients of coins moved by hand are chosen. */
public enum CoinGrantTarget {
    /** Exactly one student. */
    SINGLE,
    /** The students the request lists. */
    SELECTED,
    /** Every active account of the cohort; the request lists nobody. */
    ALL_ACTIVE
}
