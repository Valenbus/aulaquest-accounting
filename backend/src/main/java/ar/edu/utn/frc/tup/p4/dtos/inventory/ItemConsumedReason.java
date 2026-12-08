package ar.edu.utn.frc.tup.p4.dtos.inventory;

/**
 * Why an item reached CONSUMED, as ITEM_CONSUMED publishes it in {@code reason}.
 * The name travels as is and never changes.
 */
@SuppressWarnings("PMD.CommentSize")
public enum ItemConsumedReason {
    /** The last charge of an item with charges was spent. */
    CHARGES_EXHAUSTED,
    /** A time based item reached its end. */
    EXPIRED
}
