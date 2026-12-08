package ar.edu.utn.frc.tup.p4.configs;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PAT-04: the one reading of the identity of a request. */
class GatewayActorsTest {

    private static final String PERSON = UUID.randomUUID().toString();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Una persona: sujeto, roles sin el prefijo ROLE_ y sin scopes")
    void aPersonHasRolesAndNoScopes() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(PERSON, null,
                List.of(new SimpleGrantedAuthority("ROLE_STUDENT"), new SimpleGrantedAuthority("ROLE_PROFESSOR"))));

        GatewayActor actor = GatewayActors.current().orElseThrow();

        assertEquals(PERSON, actor.subject());
        assertTrue(actor.isPerson());
        assertEquals(Set.of(PlatformRoles.STUDENT, PlatformRoles.PROFESSOR), actor.roles());
        assertTrue(actor.scopes().isEmpty());
    }

    @Test
    @DisplayName("Un servicio: rol MS y los scopes aparte, sin confundirlos con roles")
    void aServiceHasMsAndItsScopes() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "market-service", null,
                List.of(new SimpleGrantedAuthority("ROLE_MS"), new SimpleGrantedAuthority("accounting.account.read"))));

        GatewayActor actor = GatewayActors.current().orElseThrow();

        assertFalse(actor.isPerson());
        assertEquals(Set.of(PlatformRoles.MS), actor.roles());
        assertEquals(Set.of("accounting.account.read"), actor.scopes());
    }

    @Test
    @DisplayName("Sin Authentication, con el token anonimo o con un principal que no es una identidad, no hay actor")
    void withoutAVerifiedIdentityThereIsNoActor() {
        assertTrue(GatewayActors.current().isEmpty());

        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key", "anonymousUser",
                AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        assertTrue(GatewayActors.current().isEmpty());

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new Object(),
                null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        assertTrue(GatewayActors.current().isEmpty());

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(" ", null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        assertTrue(GatewayActors.current().isEmpty());
    }

    @Test
    @DisplayName("Un token sin autenticar no es un actor")
    void anUnauthenticatedTokenIsNotAnActor() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(PERSON, null));

        assertTrue(GatewayActors.current().isEmpty());
    }

    @Test
    @DisplayName("El UserDetails de un usuario de prueba da su nombre como sujeto")
    void aUserDetailsPrincipalNamesItsSubject() {
        User user = new User(PERSON, "n/a", List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));

        assertEquals(PERSON, GatewayActors.current().orElseThrow().subject());
    }
}
