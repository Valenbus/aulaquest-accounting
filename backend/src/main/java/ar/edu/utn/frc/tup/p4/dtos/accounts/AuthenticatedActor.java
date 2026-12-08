package ar.edu.utn.frc.tup.p4.dtos.accounts;

import java.util.Set;

/**
 * Internal identity snapshot produced only after platform authentication succeeds.
 * Constructing this DTO is not proof of authentication; never deserialize it from a client.
 * @param subjectId authenticated external actor identifier
 * @param roles verified platform roles, mapped by the real identity adapter
 */
public record AuthenticatedActor(String subjectId, Set<String> roles) {

    /**
     * Copies verified roles so callers cannot mutate an established identity.
     * @param subjectId nonblank external actor identifier
     * @param roles nonnull verified role set
     */
    public AuthenticatedActor {
        if (subjectId == null || subjectId.isBlank()) {
            throw new IllegalArgumentException("Authenticated subject identifier is required");
        }
        roles = Set.copyOf(roles);
    }
}
