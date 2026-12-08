package ar.edu.utn.frc.tup.p4.entity.inventory;

import ar.edu.utn.frc.tup.p4.shared.TransactionPhase;

/**
 * Transitions of an inventory item: the ones a challenge causes, plus the
 * purchase, the revocation and the expiry, which have no challenge.
 */
public enum ItemTransitionType {
    /** Mercado confirmed the purchase: the item entered the inventory, AVAILABLE. */
    ACQUIRED,
    /** Mercado revoked an unfinished purchase: AVAILABLE or EQUIPPED to REVOKED. */
    REVOKED,
    /** A challenge took an equipped item: EQUIPPED to RESERVED. */
    RESERVED,
    /** A challenge gave the item back, no charge spent: to AVAILABLE. */
    RELEASED,
    /** A challenge closed: to AVAILABLE, or to CONSUMED on the last charge. */
    RESOLVED,
    /** A reversal of the attempt gave back the charge it had spent. */
    CHARGE_RESTORED,
    /** A rectification to disapproved spent a charge of a shield. */
    RECTIFICATION_SPENT,
    /** A rectification to approved gave back the charge of a shield. */
    RECTIFICATION_RESTORED,
    /** A time based item ended with no challenge: AVAILABLE or EQUIPPED to CONSUMED. */
    EXPIRED;

    /**
     * Transaction phase (#456). No default: a new type states its own.
     * Reserving and releasing belong to the attempt, though not listed.
     * @return the phase
     */
    public TransactionPhase transactionPhase() {
        return switch (this) {
            case ACQUIRED -> TransactionPhase.ORDER;
            case RESERVED, RELEASED, RESOLVED -> TransactionPhase.ATTEMPT;
            case RECTIFICATION_SPENT, RECTIFICATION_RESTORED -> TransactionPhase.FIX;
            case REVOKED, CHARGE_RESTORED -> TransactionPhase.UNDO;
            case EXPIRED -> TransactionPhase.STANDALONE;
        };
    }
}
