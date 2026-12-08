package ar.edu.utn.frc.tup.p4.configs;

import java.util.Set;

// The only reading of the identity of a request (PAT-04): each domain builds
// its own view on top of this (accounts, coins, inventory), never its own
// reading of the SecurityContext. Roles are the PlatformRoles names without
// the ROLE_ prefix (MS for a service); scopes are empty for a person.
/**
 * Who made the current request, as GatewayIdentityFilter verified it.
 * @param subject UUID of the person, or client id of the service
 * @param type person or service
 * @param roles platform roles without the ROLE_ prefix
 * @param scopes scopes of a service, without the MS one
 */
public record GatewayActor(String subject, PrincipalType type, Set<String> roles, Set<String> scopes) {

    /** Kind of principal behind the request. */
    public enum PrincipalType {
        /** A person, from X-User-Id. */
        USER,
        /** Another microservice, from X-Service-Id. */
        SERVICE
    }

    /**
     * Copies the sets, so the record cannot change after it is built.
     * @param subject UUID of the person, or client id of the service
     * @param type person or service
     * @param roles platform roles without the ROLE_ prefix
     * @param scopes scopes of a service, without the MS one
     */
    public GatewayActor {
        roles = Set.copyOf(roles);
        scopes = Set.copyOf(scopes);
    }

    /**
     * Tells whether the actor has a platform role.
     * @param role platform name, such as PlatformRoles.ADMIN
     * @return true if it has it
     */
    public boolean hasRole(String role) {
        return roles.contains(role);
    }

    /**
     * Tells whether a person is behind the request.
     * @return true for a person, false for a service
     */
    public boolean isPerson() {
        return type == PrincipalType.USER;
    }
}
