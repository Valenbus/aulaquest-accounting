package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import java.util.Arrays;
import java.util.Optional;

/**
 * How a collective goal ended, which decides the debit type of each hold.
 *
 * <p>Mandatory and without a default: assuming GOAL_REACHED would charge a
 * student coins that had to be returned.</p>
 */
public enum CollectiveSettlement {
    /** The goal reached its target amount: every contributor pays what was held. */
    GOAL_REACHED(CoinDebitType.COLLECTIVE_PURCHASE_DEBIT),
    /** The goal failed and the professor configured the coins as forfeited. */
    GOAL_FORFEITED(CoinDebitType.COLLECTIVE_FORFEIT_DEBIT);

    /**
     * Debit of a contribution charged this way. Two types, not one with a
     * flag, so the history can tell a reached goal from a forfeited one.
     */
    private final CoinDebitType debitType;

    CollectiveSettlement(CoinDebitType debit) {
        this.debitType = debit;
    }

    /** @return the debit type written in the ledger for a contribution charged this way */
    public CoinDebitType toDebitType() {
        return debitType;
    }

    /**
     * Maps the settlement value of an incoming command, without guessing.
     * @param value raw value from the payload
     * @return the settlement, or empty when the value is absent or unknown
     */
    public static Optional<CollectiveSettlement> from(String value) {
        return Arrays.stream(values())
                .filter(settlement -> settlement.name().equals(value))
                .findFirst();
    }
}
