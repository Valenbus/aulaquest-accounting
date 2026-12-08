package ar.edu.utn.frc.tup.p4.services.inventory.ports;

import java.util.Optional;

/**
 * Identity boundary of the inventory queries. The real implementation reads
 * the Authentication that the gateway identity filter builds from the
 * platform headers; inventory never invents its own mechanism. A test double
 * stands in until that filter reaches the shared branch.
 */
public interface InventoryIdentityPort {

    /**
     * Returns the authenticated caller of the current request.
     * @return the actor, or empty when the request carries no authenticated identity
     */
    Optional<InventoryActor> currentActor();
}
