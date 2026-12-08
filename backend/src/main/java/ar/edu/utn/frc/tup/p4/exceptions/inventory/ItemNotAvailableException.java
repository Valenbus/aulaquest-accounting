package ar.edu.utn.frc.tup.p4.exceptions.inventory;

import java.util.List;
import java.util.UUID;

/**
 * Raised by reserveItemsForChallenge when at least one requested instance is
 * missing, owned by another account, or not EQUIPPED. Nothing is transitioned:
 * Persona 6 treats this as a full rejection of the composite reservation and
 * rolls back the life_hold she already created.
 */
public final class ItemNotAvailableException extends RuntimeException {

    /** Serialization version. */
    private static final long serialVersionUID = 1L;

    /**
     * Creates the error identifying every instance that could not be reserved.
     * @param unavailableItemInstanceIds ids rejected by ownership or state validation
     */
    public ItemNotAvailableException(List<UUID> unavailableItemInstanceIds) {
        super("Items not available to reserve: " + unavailableItemInstanceIds);
    }
}
