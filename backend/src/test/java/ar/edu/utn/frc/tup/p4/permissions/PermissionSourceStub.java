package ar.edu.utn.frc.tup.p4.permissions;

import ar.edu.utn.frc.tup.p4.authz.PermissionSnapshot;
import ar.edu.utn.frc.tup.p4.authz.PermissionSource;
import ar.edu.utn.frc.tup.p4.authz.PermissionSourceRejectedException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Effective permissions the tests decide, in place of the HTTP call to Users.
 * Each test sets what a person has; nothing else is answered.
 */
public class PermissionSourceStub implements PermissionSource {

    private final Map<UUID, PermissionSnapshot> snapshots = new ConcurrentHashMap<>();

    /**
     * What Users would answer for a person.
     * @param userId the person
     * @param organizationId the organization of their account
     * @param permissions their effective permissions
     */
    public void grant(String userId, String organizationId, String... permissions) {
        UUID user = UUID.fromString(userId);
        snapshots.put(user, new PermissionSnapshot(user, UUID.fromString(organizationId), 1, Set.of(permissions)));
    }

    /** Forgets every person. */
    public void clear() {
        snapshots.clear();
    }

    @Override
    public PermissionSnapshot load(UUID userId) {
        PermissionSnapshot snapshot = snapshots.get(userId);
        if (snapshot == null) {
            throw new PermissionSourceRejectedException();
        }
        return snapshot;
    }
}
