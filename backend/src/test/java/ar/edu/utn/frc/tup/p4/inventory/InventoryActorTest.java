package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryActor;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryRole;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Identity snapshot: requires a subject and cannot change after being built. */
class InventoryActorTest {

    @Test
    void reportsTheRolesItWasBuiltWith() {
        InventoryActor actor = new InventoryActor("user-1", Set.of(InventoryRole.ALUMNO));

        assertTrue(actor.hasRole(InventoryRole.ALUMNO));
        assertFalse(actor.hasRole(InventoryRole.ADMIN));
    }

    @Test
    void laterChangesToTheOriginalSetDoNotAffectTheActor() {
        Set<InventoryRole> roles = new HashSet<>(Set.of(InventoryRole.ALUMNO));
        InventoryActor actor = new InventoryActor("user-1", roles);

        roles.add(InventoryRole.ADMIN);

        assertFalse(actor.hasRole(InventoryRole.ADMIN));
    }

    @Test
    void nullRolesMeanNoRoles() {
        InventoryActor actor = new InventoryActor("user-1", null);

        assertTrue(actor.roles().isEmpty());
    }

    @Test
    void aBlankOrMissingSubjectIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new InventoryActor(null, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new InventoryActor(" ", Set.of()));
    }
}
