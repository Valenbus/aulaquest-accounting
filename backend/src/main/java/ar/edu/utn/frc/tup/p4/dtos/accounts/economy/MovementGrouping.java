package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

/**
 * What a page of the movements of a cohort counts (tpi-accounting#456). By entry, as it always did:
 * each row is one entry and a transaction can be split across two pages. By transaction, with
 * {@code group=transaction}: the page holds whole transactions, and page, size, total_elements
 * and total_pages count transactions. The rows keep the same shape in both.
 */
public enum MovementGrouping {
    /** One entry counts as one: the behavior without the parameter. */
    ENTRY,
    /** The entries of one account that share a phase and a reference count as one. */
    TRANSACTION;

    /** Value of the query parameter that asks for whole transactions. */
    public static final String TRANSACTION_PARAMETER = "transaction";
}
