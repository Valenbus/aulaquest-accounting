package ar.edu.utn.frc.tup.p4.dtos.coins;

import java.util.Set;

/**
 * Internal identity snapshot built from the Spring Security Authentication that
 * the gateway header filter establishes for each private request.
 * Same shape as person 1's AuthenticatedActor, which depends on the
 * app.accounts.queries-enabled flag that coins history must not depend on.
 * @param subjectId external actor identifier (X-User-Id)
 * @param roles verified platform roles, lower-case invariant free
 */
public record ActorIdentity(String subjectId, Set<String> roles) {

    /**
     * Copies verified roles so callers cannot mutate an established identity.
     * @param subjectId nonblank external subject identifier
     * @param roles nonnull verified role set
     */
    public ActorIdentity {
        if (subjectId == null || subjectId.isBlank()) {
            throw new IllegalArgumentException("Authenticated subject identifier is required");
        }
        roles = Set.copyOf(roles);
    }
}
