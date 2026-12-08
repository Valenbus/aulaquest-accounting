package ar.edu.utn.frc.tup.p4.configs;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;

// PAT-04: antes habia tres lectores del SecurityContext (cuentas, monedas e
// inventario), con reglas distintas para el token anonimo, los scopes y los
// roles, y otro suelto (last_updated_user). Este
// es el unico: los demas son vistas de dominio sobre lo que devuelve. Lee lo que
// escribio GatewayIdentityFilter, nunca un header: asi los roles salen siempre
// con la regla del filtro (SEC-03).
/**
 * Reads the actor of the current request from the Authentication that
 * GatewayIdentityFilter built.
 */
public final class GatewayActors {

    private GatewayActors() {
    }

    /**
     * The actor of the work on this thread.
     * @return the actor, or empty without a verified identity: no request, a
     *         public route, a rejected set of headers or the anonymous token
     */
    public static Optional<GatewayActor> current() {
        return from(SecurityContextHolder.getContext().getAuthentication());
    }

    /**
     * The actor behind an Authentication.
     * @param authentication the one the filter built, or any other
     * @return the actor, or empty if it is not a verified Gateway identity
     */
    public static Optional<GatewayActor> from(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return Optional.empty();
        }
        String subject = subjectOf(authentication.getPrincipal());
        if (subject == null || subject.isBlank()) {
            return Optional.empty();
        }
        Set<String> roles = new HashSet<>();
        Set<String> scopes = new HashSet<>();
        for (GrantedAuthority granted : authentication.getAuthorities()) {
            String authority = granted.getAuthority();
            if (authority == null) {
                continue;
            }
            if (authority.startsWith(PlatformRoles.AUTHORITY_PREFIX)) {
                roles.add(authority.substring(PlatformRoles.AUTHORITY_PREFIX.length()));
            } else {
                scopes.add(authority);
            }
        }
        GatewayActor.PrincipalType type = roles.contains(PlatformRoles.MS)
                ? GatewayActor.PrincipalType.SERVICE : GatewayActor.PrincipalType.USER;
        return Optional.of(new GatewayActor(subject, type, roles, scopes));
    }

    // The filter puts the subject as a String principal. A UserDetails (the
    // principal of a test with a mock user) names its subject too; any other
    // object is not an identity, and its toString is never read as one.
    private static String subjectOf(Object principal) {
        if (principal instanceof String subject) {
            return subject;
        }
        if (principal instanceof UserDetails user) {
            return user.getUsername();
        }
        return null;
    }
}
