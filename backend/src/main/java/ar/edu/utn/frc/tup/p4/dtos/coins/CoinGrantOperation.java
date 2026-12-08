package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;

/** Direction of coins moved by hand; each one has its own ledger type. */
public enum CoinGrantOperation {
    /** Adds coins to the balance. */
    CREDIT(CoinMovementType.MANUAL_GRANT_CREDIT),
    /** Takes coins from what the student has available. */
    DEBIT(CoinMovementType.MANUAL_GRANT_DEBIT);

    /** Ledger type of the entries of this operation. */
    private final CoinMovementType movementType;

    CoinGrantOperation(CoinMovementType ledgerType) {
        this.movementType = ledgerType;
    }

    /** @return ledger type of the entries of this operation */
    public CoinMovementType toMovementType() {
        return movementType;
    }
}
