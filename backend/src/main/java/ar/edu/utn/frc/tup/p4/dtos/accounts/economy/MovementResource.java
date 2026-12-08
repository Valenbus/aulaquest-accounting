package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

/** Ledger a movement of the cohort comes from. */
public enum MovementResource {
    /** coins_ledgers. */
    COINS,
    /** lives_ledgers. */
    LIVES,
    /** inventory_item_transitions, only the kinds of the item history of a student. */
    ITEMS
}
