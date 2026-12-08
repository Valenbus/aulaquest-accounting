package ar.edu.utn.frc.tup.p4.services.inventory;

/**
 * What one run of the item expiry job did.
 * @param listed items that had ended when the batch was read
 * @param expired items the run moved to CONSUMED
 * @param failed items whose transaction failed; they are listed again next run
 */
public record InventoryExpirationRun(int listed, int expired, int failed) {
}
