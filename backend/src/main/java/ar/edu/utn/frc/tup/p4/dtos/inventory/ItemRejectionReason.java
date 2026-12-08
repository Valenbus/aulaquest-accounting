package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.dtos.AccountingResultCode;

/**
 * Reason an equip or unequip request rejected one specific item instance. The
 * name travels as reason and never changes; its code is the one the front
 * translates.
 */
@SuppressWarnings("PMD.CommentSize")
public enum ItemRejectionReason {
    /** The item exists but is not in the state required for the transition. */
    ITEM_NOT_AVAILABLE(AccountingResultCode.ACCOUNTING_ITEM_NOT_AVAILABLE),
    /** The item belongs to a different account than the requesting student. */
    ITEM_NOT_OWNED_BY_STUDENT(AccountingResultCode.ACCOUNTING_ITEM_NOT_OWNED),
    /** The purchase that credited the item is not confirmed yet: its coin hold is not COMMITTED. */
    PURCHASE_NOT_CONFIRMED(AccountingResultCode.ACCOUNTING_ITEM_PURCHASE_NOT_CONFIRMED),
    /**
     * The row does not admit the item's scope, or (equip command) the scope admits two
     * rows and the command names none.
     */
    ROW_NOT_ALLOWED(AccountingResultCode.ACCOUNTING_ITEM_ROW_NOT_ALLOWED),
    /** Another instance with the same effect is equipped in this row. */
    DUPLICATE_EFFECT_IN_ROW(AccountingResultCode.ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW),
    /** A time based item (#447) has already ended: it is not equipped. */
    ITEM_EXPIRED(AccountingResultCode.ACCOUNTING_ITEM_EXPIRED);

    /** Code of the reason under the shared error contract. */
    private final AccountingResultCode sharedCode;

    ItemRejectionReason(AccountingResultCode codeOfReason) {
        this.sharedCode = codeOfReason;
    }

    /**
     * Code of this reason under the shared error contract.
     * @return the code
     */
    public AccountingResultCode code() {
        return sharedCode;
    }
}
