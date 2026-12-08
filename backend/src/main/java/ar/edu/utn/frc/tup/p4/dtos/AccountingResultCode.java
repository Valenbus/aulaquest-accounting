package ar.edu.utn.frc.tup.p4.dtos;

/**
 * Code of a result that varies inside a successful response (rejected[] of
 * equipping, failures[] of a reconciliation), under the shared error contract
 * (tpi-accounting#247): the front translates it the same way it translates the
 * code of an ErrorApi. It is apart from AccountingErrorCode because it never
 * goes with an HTTP error status. A code is never renamed nor reused, and none
 * repeats a name of AccountingErrorCode. The catalog is
 * docs/api_doc/error-catalog.md (ErrorCodeCatalogTest).
 */
@SuppressWarnings("PMD.CommentSize") // one line per code of the contract
public enum AccountingResultCode {
    /** The item is not in the state the transition needs (reserved, consumed). */
    ACCOUNTING_ITEM_NOT_AVAILABLE,
    /** The item belongs to another account. */
    ACCOUNTING_ITEM_NOT_OWNED,
    /** The purchase that credited the item is not confirmed yet. */
    ACCOUNTING_ITEM_PURCHASE_NOT_CONFIRMED,
    /** The row chosen for the item does not admit its scope (e.g. a practical item in Theoretical). */
    ACCOUNTING_ITEM_ROW_NOT_ALLOWED,
    /** Another equipped instance already has this effect in the chosen row. */
    ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW,
    /** A time based item has already ended, so it cannot be equipped. */
    ACCOUNTING_ITEM_EXPIRED,
    /** One account could not be read during a reconciliation; the rest of the batch went on. */
    ACCOUNTING_RECONCILIATION_FAILED
}
