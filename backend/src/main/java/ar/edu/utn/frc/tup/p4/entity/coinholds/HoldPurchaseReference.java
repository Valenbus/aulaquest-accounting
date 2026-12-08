package ar.edu.utn.frc.tup.p4.entity.coinholds;

/**
 * What Market sold with the hold, kept as opaque data so another service (LLM,
 * for AI credits) can check that a hold backs that purchase (issue #434).
 * Accounting never interprets or computes with these values. Both are optional
 * and independent: null means Market did not send it.
 * @param offerId Market offer, non-blank, up to 64 characters, or null
 * @param creditsQuantity units sold, greater than zero, or null
 */
public record HoldPurchaseReference(String offerId, Integer creditsQuantity) {

    /** Length of the coin_holds.offer_id column. */
    public static final int MAX_OFFER_ID_LENGTH = 64;

    /** A hold without purchase data, as every order other than AI credits. */
    public static final HoldPurchaseReference NONE = new HoldPurchaseReference(null, null);

    /** Rejects values the coin_holds checks would reject. */
    public HoldPurchaseReference {
        // Mensajes con el campo de cable: el parser los reenvia tal cual.
        if (offerId != null && (offerId.isBlank() || offerId.length() > MAX_OFFER_ID_LENGTH)) {
            throw new IllegalArgumentException("Blank or oversized offer_id");
        }
        if (creditsQuantity != null && creditsQuantity <= 0) {
            throw new IllegalArgumentException("credits_quantity must be greater than zero");
        }
    }
}
