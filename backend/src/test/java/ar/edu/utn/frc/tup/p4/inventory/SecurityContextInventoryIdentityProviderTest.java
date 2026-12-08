package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.configs.GatewayIdentityFilter;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.SecurityContextInventoryIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryActor;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryRole;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Inventory identity: what the gateway filter grants, translated to inventory roles. */
class SecurityContextInventoryIdentityProviderTest {

    private final SecurityContextInventoryIdentityProvider provider = new SecurityContextInventoryIdentityProvider();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void noAuthenticationMeansNoActor() {
        assertTrue(provider.currentActor().isEmpty());
    }

    @Test
    void everyPlatformRoleIsTranslatedToItsInventoryRole() {
        authenticate("user-1", "ROLE_STUDENT");
        assertEquals(Set.of(InventoryRole.ALUMNO), provider.currentActor().orElseThrow().roles());
        authenticate("user-1", "ROLE_PROFESSOR");
        assertEquals(Set.of(InventoryRole.PROFESOR), provider.currentActor().orElseThrow().roles());
        authenticate("user-1", "ROLE_ADMIN");
        assertEquals(Set.of(InventoryRole.ADMIN), provider.currentActor().orElseThrow().roles());
        authenticate("roadmap", "ROLE_MS");
        assertEquals(Set.of(InventoryRole.MS), provider.currentActor().orElseThrow().roles());
    }

    @Test
    void theSubjectIsTheAuthenticatedPrincipal() {
        authenticate("stu-8821", "ROLE_STUDENT");

        assertEquals("stu-8821", provider.currentActor().orElseThrow().subjectId());
    }

    @Test
    void aGestorHasNoInventoryRole() {
        authenticate("user-1", "ROLE_GESTOR");

        assertTrue(provider.currentActor().orElseThrow().roles().isEmpty());
    }

    @Test
    void scopesAndUnknownAuthoritiesAreIgnored() {
        authenticate("roadmap", "ROLE_MS", "SCOPE_items.read", "ROLE_SOMETHING_ELSE");

        assertEquals(Set.of(InventoryRole.MS), provider.currentActor().orElseThrow().roles());
    }

    @Test
    void severalRolesAreAllKept() {
        authenticate("user-1", "ROLE_STUDENT", "ROLE_ADMIN");

        assertEquals(Set.of(InventoryRole.ALUMNO, InventoryRole.ADMIN), provider.currentActor().orElseThrow().roles());
    }

    @Test
    void anAuthenticatedCallerWithoutAnyKnownRoleIsAnActorWithNoRoles() {
        authenticate("user-1", "SCOPE_only");

        assertTrue(provider.currentActor().orElseThrow().roles().isEmpty());
    }

    @Test
    void anAnonymousTokenIsNotAnActor() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key", "anonymousUser",
                List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));

        assertTrue(provider.currentActor().isEmpty());
    }

    @Test
    void anUnauthenticatedTokenIsNotAnActor() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("user-1", "x"));

        assertTrue(provider.currentActor().isEmpty());
    }

    @Test
    void aPrincipalThatIsNotAStringIsNotAnActor() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new Object(), null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));

        assertTrue(provider.currentActor().isEmpty());
    }

    @Test
    void aBlankSubjectIsNotAnActor() {
        authenticate(" ", "ROLE_ADMIN");

        assertTrue(provider.currentActor().isEmpty());
    }

    // ---- through the real gateway filter of develop, from the headers on ----------------------

    @Test
    void aStudentHeaderFromTheGatewayBecomesAnAlumnoActor() throws Exception {
        Optional<InventoryActor> actor = actorSeenThroughTheFilter(userRequest("00000000-0000-4000-8000-0000000000a1", "ALUMNO"));

        assertEquals("00000000-0000-4000-8000-0000000000a1", actor.orElseThrow().subjectId());
        assertEquals(Set.of(InventoryRole.ALUMNO), actor.orElseThrow().roles());
    }

    @Test
    void anAdministratorHeaderBecomesAnAdminActor() throws Exception {
        Optional<InventoryActor> actor = actorSeenThroughTheFilter(userRequest("00000000-0000-4000-8000-0000000000ad", "ADMIN"));

        assertEquals(Set.of(InventoryRole.ADMIN), actor.orElseThrow().roles());
    }

    @Test
    void aServiceCallBecomesAnMsActorWhoseSubjectIsTheServiceId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Principal-Type", "service");
        request.addHeader("X-Service-Id", "roadmap-service");
        request.addHeader("X-Service-Scopes", "MS items.read");

        Optional<InventoryActor> actor = actorSeenThroughTheFilter(request);

        assertEquals("roadmap-service", actor.orElseThrow().subjectId());
        assertEquals(Set.of(InventoryRole.MS), actor.orElseThrow().roles());
    }

    @Test
    void headersWithoutAPrincipalTypeGiveNoActor() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-User-Id", "00000000-0000-4000-8000-0000000000a1");
        request.addHeader("X-User-Roles", "ALUMNO");

        assertTrue(actorSeenThroughTheFilter(request).isEmpty());
    }

    private Optional<InventoryActor> actorSeenThroughTheFilter(MockHttpServletRequest request) throws Exception {
        AtomicReference<Optional<InventoryActor>> seen = new AtomicReference<>(Optional.empty());
        new GatewayIdentityFilter().doFilter(request, new MockHttpServletResponse(),
                (req, res) -> seen.set(provider.currentActor()));
        return seen.get();
    }

    private static MockHttpServletRequest userRequest(String userId, String roles) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Principal-Type", "user");
        request.addHeader("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID);
        request.addHeader("X-User-Id", userId);
        request.addHeader("X-User-Roles", roles);
        return request;
    }

    private static void authenticate(String principal, String... authorities) {
        List<GrantedAuthority> granted = new ArrayList<>();
        for (String authority : authorities) {
            granted.add(new SimpleGrantedAuthority(authority));
        }
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, granted));
    }
}
