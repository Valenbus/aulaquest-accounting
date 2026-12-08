package ar.edu.utn.frc.tup.p4.services.inventory.ports;

import java.util.Set;

/**
 * Identity snapshot of the authenticated caller, built only from what the
 * platform authenticated. Never deserialize it from a client.
 * @param subjectId X-User-Id of the person, or X-Service-Id of a service
 * @param roles roles granted to the caller; never null
 */
public record InventoryActor(String subjectId, Set<InventoryRole> roles) {

    /**
     * Copies the roles so the snapshot cannot change afterwards.
     * @param subjectId identifier of the person or service
     * @param roles roles granted to the caller
     */
    @SuppressWarnings("PMD.UnusedAssignment")
    public InventoryActor {
        if (subjectId == null || subjectId.isBlank()) {
            throw new IllegalArgumentException("subjectId is required");
        }
        roles = roles == null ? Set.of() : Set.copyOf(roles);
    }

    /**
     * Tells whether the caller holds a role.
     * @param role role to look for
     * @return true when the caller holds it
     */
    public boolean hasRole(InventoryRole role) {
        return roles.contains(role);
    }
}
