package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.configs.GatewayActors;
import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryActor;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryIdentityPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryRole;
import lombok.NoArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The inventory view of the caller: GatewayActors reads it (PAT-04) and this
 * only translates the platform roles (STUDENT, PROFESSOR, ADMIN, MS) to
 * inventory roles and ignores scopes. Either inventory flag loads it, because
 * the read routes and the equipment selection both need it and are not on in
 * the same profiles.
 */
@Component
@NoArgsConstructor
// With both flags off it stays out of the context (InventoryQueryFlagOffTest).
@ConditionalOnExpression("'${app.inventory.queries.enabled:false}' == 'true'"
        + " or '${app.inventory.equipment.enabled:false}' == 'true'")
public class SecurityContextInventoryIdentityProvider implements InventoryIdentityPort {

    /**
     * Inventory role of each platform role: the platform role (English, as
     * Users names it) becomes the inventory role (Spanish, as the domain names
     * it). GESTOR has no inventory role on purpose: no inventory route admits it.
     */
    private static final Map<String, InventoryRole> ROLES = Map.of(
            PlatformRoles.STUDENT, InventoryRole.ALUMNO,
            PlatformRoles.PROFESSOR, InventoryRole.PROFESOR,
            PlatformRoles.ADMIN, InventoryRole.ADMIN,
            PlatformRoles.MS, InventoryRole.MS);

    /**
     * {@inheritDoc}
     */
    @Override
    public Optional<InventoryActor> currentActor() {
        return GatewayActors.current().map(actor -> new InventoryActor(actor.subject(), inventoryRoles(actor.roles())));
    }

    private static Set<InventoryRole> inventoryRoles(Set<String> platformRoles) {
        return platformRoles.stream()
                .map(ROLES::get)
                .filter(role -> role != null)
                .collect(Collectors.toSet());
    }
}
