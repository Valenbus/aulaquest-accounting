package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.authz.AuthzIdentity;
import ar.edu.utn.frc.tup.p4.authz.LegacyAuthorization;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformRolesTest {

    private final LegacyAuthorization legacy = new AuthzConfig().authzLegacyAuthorization();

    @Test
    @DisplayName("Los alias en español pasan a su rol de plataforma; el resto queda igual")
    void spanishAliasesBecomeTheirPlatformRole() {
        assertEquals(PlatformRoles.STUDENT, PlatformRoles.canonical("ALUMNO"));
        assertEquals(PlatformRoles.PROFESSOR, PlatformRoles.canonical("PROFESOR"));
        assertEquals(PlatformRoles.ADMIN, PlatformRoles.canonical("ADMIN"));
        assertEquals("ROLE_DESCONOCIDO", PlatformRoles.canonical("ROLE_DESCONOCIDO"));
        assertNull(PlatformRoles.canonical(null));
    }

    @Test
    @DisplayName("canonical no recorta ni cambia mayusculas: cada punto de entrada mantiene su regla")
    void canonicalNeitherTrimsNorChangesTheCase() {
        assertEquals("alumno", PlatformRoles.canonical("alumno"));
        assertEquals(" ALUMNO", PlatformRoles.canonical(" ALUMNO"));
    }

    @Test
    @DisplayName("Los roles de una persona son los del enum Role de users-service")
    void personRolesAreTheOnesOfUsers() {
        assertEquals(Set.of("STUDENT", "PROFESSOR", "ADMIN", "GESTOR"), PlatformRoles.PERSON_ROLES);
        assertEquals("ROLE_MS", PlatformRoles.authority(PlatformRoles.MS));
    }

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("SEC-03: la politica legacy usa los roles que verifico el filtro, no el header crudo")
    void theLegacyPolicyUsesTheRolesTheFilterVerified() {
        // El filtro acepto solo STUDENT del header "STUDENT,admin": el admin en minusculas no cuenta.
        authenticate(PlatformRoles.STUDENT);

        assertTrue(legacy.allowed(identity("STUDENT", "admin"), new String[] {"STUDENT"}));
        assertFalse(legacy.allowed(identity("STUDENT", "admin"), new String[] {"ADMIN"}));
    }

    @Test
    @DisplayName("SEC-03: un alias ya llega canonico desde el filtro y la politica lo acepta")
    void theLegacyPolicyAcceptsWhatTheFilterCanonicalized() {
        authenticate(PlatformRoles.PROFESSOR, PlatformRoles.GESTOR);

        assertTrue(legacy.allowed(identity("PROFESOR"), new String[] {"PROFESSOR"}));
        assertTrue(legacy.allowed(identity("GESTOR"), new String[] {"ADMIN", "GESTOR"}));
        assertFalse(legacy.allowed(identity("PROFESOR"), new String[] {"ADMIN"}));
    }

    @Test
    @DisplayName("SEC-03: sin identidad verificada no hay rol, aunque el header traiga uno")
    void withoutAVerifiedIdentityNoRoleCounts() {
        assertFalse(legacy.allowed(identity("ADMIN"), new String[] {"ADMIN"}));
        assertTrue(legacy.allowed(identity("ADMIN"), new String[0]), "sin roles pedidos alcanza la identidad valida");
    }

    private static void authenticate(String... roles) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                UUID.randomUUID().toString(), null,
                java.util.Arrays.stream(roles).map(role -> new SimpleGrantedAuthority(PlatformRoles.authority(role)))
                        .toList()));
    }

    private static AuthzIdentity identity(String... headerRoles) {
        return new AuthzIdentity(UUID.randomUUID(), UUID.randomUUID(), Set.of(headerRoles), false, true,
                null, null, null);
    }
}
