package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Consumes identity headers verified and replaced by the private API Gateway.
 * The Gateway erases the reserved headers and injects one coherent set, so a
 * set that is not coherent did not come from it: the request stays without
 * identity and the security chain answers 401.
 */
@Component
@NoArgsConstructor
@Slf4j
public class GatewayIdentityFilter extends OncePerRequestFilter {
    private static final String PRINCIPAL_USER = "user";
    private static final String PRINCIPAL_SERVICE = "service";
    private static final String SERVICE_ROLE = PlatformRoles.MS;
    private static final String ROLE_PREFIX = PlatformRoles.AUTHORITY_PREFIX;
    private static final String USER_ID = "X-User-Id";
    private static final String USER_ROLES = "X-User-Roles";
    private static final String SERVICE_ID = "X-Service-Id";
    private static final String SERVICE_SCOPES = "X-Service-Scopes";
    /** X-User-Id is the sub of a person: a UUID in its canonical form. */
    private static final Pattern UUID_FORMAT = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    /** Scope that changes nothing, for a request without a person's organization. */
    private static final OrganizationContext.Scope NO_SCOPE = () -> { };

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UsernamePasswordAuthenticationToken authentication = authenticate(request);
        try (OrganizationContext.Scope ignored = organizationScope(request, authentication)) {
            if (authentication != null) {
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    // Only the X-Organization-Id header: the Gateway writes it from the signed
    // org_id claim (a person's or a service's) and drops what the caller sent.
    // A service's organization_id query is never a source, only compared.
    // OrganizationContextInterceptor answers a call without one.
    /**
     * The organization of the caller; a malformed value is never one.
     * @param request incoming request
     * @param authentication the identity already built, or null
     * @return the scope of the caller's organization, or one that changes nothing
     */
    private static OrganizationContext.Scope organizationScope(HttpServletRequest request,
                                                                UsernamePasswordAuthenticationToken authentication) {
        if (authentication == null) {
            return NO_SCOPE;
        }
        String organizationId = request.getHeader(OrganizationContext.HEADER);
        if (!present(organizationId)) {
            return NO_SCOPE;
        }
        if (!OrganizationContext.isValid(organizationId)) {
            log.warn("Gateway organization ignored: not a UUID");
            return NO_SCOPE;
        }
        return OrganizationContext.open(organizationId);
    }

    /**
     * Builds the identity, or null when the headers are not a coherent set.
     * @param request incoming request
     * @return the authentication, or null
     */
    private UsernamePasswordAuthenticationToken authenticate(HttpServletRequest request) {
        String principalType = request.getHeader("X-Principal-Type");
        if (PRINCIPAL_USER.equalsIgnoreCase(principalType)) {
            return authenticateUser(request);
        }
        if (PRINCIPAL_SERVICE.equalsIgnoreCase(principalType)) {
            return authenticateService(request);
        }
        if (present(principalType)) {
            return rejected("unknown principal type");
        }
        // No principal type: a public route, or a request without identity.
        return null;
    }

    private UsernamePasswordAuthenticationToken authenticateUser(HttpServletRequest request) {
        if (present(request.getHeader(SERVICE_ID)) || present(request.getHeader(SERVICE_SCOPES))) {
            return rejected("user principal with service headers");
        }
        String userId = request.getHeader(USER_ID);
        if (userId == null || !UUID_FORMAT.matcher(userId).matches()) {
            return rejected("user id is not a UUID");
        }
        List<GrantedAuthority> roles = userRoles(request.getHeader(USER_ROLES));
        if (roles.isEmpty()) {
            return rejected("user without a known role");
        }
        return new UsernamePasswordAuthenticationToken(userId, null, roles);
    }

    // X-Service-Id is the client id of the caller (accounting-service), not a UUID.
    private UsernamePasswordAuthenticationToken authenticateService(HttpServletRequest request) {
        if (present(request.getHeader(USER_ID)) || present(request.getHeader(USER_ROLES))) {
            return rejected("service principal with user headers");
        }
        String serviceId = request.getHeader(SERVICE_ID);
        if (!present(serviceId)) {
            return rejected("service without id");
        }
        List<String> scopeNames = names(request.getHeader(SERVICE_SCOPES));
        // Without a prefix, a scope written like a role would grant that role.
        if (scopeNames.stream().anyMatch(scope -> scope.startsWith(ROLE_PREFIX))) {
            return rejected("service scope shaped like a role");
        }
        List<GrantedAuthority> scopes = serviceScopes(scopeNames);
        boolean serviceRole = scopes.stream()
                .anyMatch(authority -> (ROLE_PREFIX + SERVICE_ROLE).equals(authority.getAuthority()));
        if (!serviceRole) {
            return rejected("service without the MS scope");
        }
        return new UsernamePasswordAuthenticationToken(serviceId, null, scopes);
    }

    // Only the fixed cause is logged: never the value of an identity header.
    private static UsernamePasswordAuthenticationToken rejected(String cause) {
        log.warn("Gateway identity headers rejected: {}", cause);
        return null;
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    private List<GrantedAuthority> userRoles(String header) {
        List<GrantedAuthority> authorities = new ArrayList<>();
        if (header == null) {
            return authorities;
        }
        for (String value : header.split(",")) {
            String role = PlatformRoles.canonical(value.trim());
            if (PlatformRoles.PERSON_ROLES.contains(role)) {
                authorities.add(new SimpleGrantedAuthority(PlatformRoles.authority(role)));
            }
        }
        return authorities;
    }

    /**
     * MS becomes the role of a service and every other scope is an authority
     * with its own name, as the platform contract says.
     * @param scopeNames the scopes of X-Service-Scopes
     * @return the authorities of the service
     */
    private List<GrantedAuthority> serviceScopes(List<String> scopeNames) {
        List<GrantedAuthority> authorities = new ArrayList<>();
        for (String scope : scopeNames) {
            authorities.add(new SimpleGrantedAuthority(SERVICE_ROLE.equals(scope) ? ROLE_PREFIX + SERVICE_ROLE : scope));
        }
        return authorities;
    }

    // The platform separates the scopes with commas; spaces are accepted too.
    private static List<String> names(String header) {
        List<String> names = new ArrayList<>();
        if (header != null) {
            for (String value : header.split("[,\\s]+")) {
                if (!value.isBlank()) {
                    names.add(value.trim());
                }
            }
        }
        return names;
    }
}
