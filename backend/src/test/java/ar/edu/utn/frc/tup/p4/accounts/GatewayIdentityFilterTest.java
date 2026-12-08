package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.configs.GatewayIdentityFilter;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.SecurityContextAccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayIdentityFilterTest {
    private static final String USER = "00000000-0000-4000-8000-0000000000a1";
    private final GatewayIdentityFilter filter = new GatewayIdentityFilter();

    @Test
    void gatewayUserRolesAreTranslatedForAccountAuthorization() throws Exception {
        MockHttpServletRequest request = request("user", "X-User-Id", USER);
        request.addHeader("X-User-Roles", "ALUMNO,PROFESOR,ADMIN");
        AtomicReference<AuthenticatedActor> actor = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (incoming, outgoing) ->
                actor.set(new SecurityContextAccountIdentityProvider().currentActor()));

        assertEquals(USER, actor.get().subjectId());
        assertEquals(java.util.Set.of("STUDENT", "PROFESSOR", "ADMIN"), actor.get().roles());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void serviceIdentityGetsMsAndScopesWithoutUserRoles() throws Exception {
        MockHttpServletRequest request = request("service", "X-Service-Id", "ranking-service");
        request.addHeader("X-Service-Scopes", "MS ranking:read");
        AtomicReference<Authentication> authentication = new AtomicReference<>();
        FilterChain chain = (incoming, outgoing) ->
                authentication.set(SecurityContextHolder.getContext().getAuthentication());
        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertEquals("ranking-service", authentication.get().getName());
        assertTrue(authentication.get().getAuthorities().stream()
                .anyMatch(authority -> "ROLE_MS".equals(authority.getAuthority())));
        assertTrue(authentication.get().getAuthorities().stream()
                .anyMatch(authority -> "ranking:read".equals(authority.getAuthority())));
        assertFalse(authentication.get().getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority())));
    }

    @Test
    void missingPrincipalTypeCannotAuthenticateFromUserHeaders() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-User-Id", USER);
        request.addHeader("X-User-Roles", "ALUMNO");
        AtomicReference<Authentication> authentication = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (incoming, outgoing) ->
                authentication.set(SecurityContextHolder.getContext().getAuthentication()));

        assertNull(authentication.get());
    }

    @Test
    void serviceScopeWithoutMsDoesNotAuthenticate() throws Exception {
        MockHttpServletRequest request = request("service", "X-Service-Id", "ranking-service");
        request.addHeader("X-Service-Scopes", "ranking:read");
        AtomicReference<Authentication> authentication = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (incoming, outgoing) ->
                authentication.set(SecurityContextHolder.getContext().getAuthentication()));

        assertNull(authentication.get());
    }

    @Test
    void aUserIdThatIsNotAUuidDoesNotAuthenticate() throws Exception {
        for (String userId : new String[] {"alumno-1", "1-1-1-1-1", "", " " + USER, USER + "'--"}) {
            MockHttpServletRequest request = request("user", "X-User-Id", userId);
            request.addHeader("X-User-Roles", "ADMIN");

            assertNull(authenticationSeenBy(request), "accepted user id: [" + userId + "]");
        }
    }

    @Test
    void aUserWithoutAnyKnownRoleDoesNotAuthenticate() throws Exception {
        MockHttpServletRequest request = request("user", "X-User-Id", USER);
        request.addHeader("X-User-Roles", "ROOT");

        assertNull(authenticationSeenBy(request));
    }

    @Test
    void aManagerIsAPlatformRoleAndAuthenticates() throws Exception {
        MockHttpServletRequest request = request("user", "X-User-Id", USER);
        request.addHeader("X-User-Roles", "GESTOR");

        Authentication authentication = authenticationSeenBy(request);

        assertEquals(USER, authentication.getName());
        assertEquals(java.util.List.of("ROLE_GESTOR"), authentication.getAuthorities().stream()
                .map(authority -> authority.getAuthority()).toList());
    }

    @Test
    void aManagerRoleIsKeptNextToTheOtherRoles() throws Exception {
        MockHttpServletRequest request = request("user", "X-User-Id", USER);
        request.addHeader("X-User-Roles", "ADMIN,GESTOR");

        assertEquals(java.util.List.of("ROLE_ADMIN", "ROLE_GESTOR"), authenticationSeenBy(request)
                .getAuthorities().stream().map(authority -> authority.getAuthority()).toList());
    }

    @Test
    void anUnknownPrincipalTypeDoesNotAuthenticate() throws Exception {
        MockHttpServletRequest request = request("admin", "X-User-Id", USER);
        request.addHeader("X-User-Roles", "ADMIN");

        assertNull(authenticationSeenBy(request));
    }

    @Test
    void aUserPrincipalWithServiceHeadersDoesNotAuthenticate() throws Exception {
        MockHttpServletRequest request = request("user", "X-User-Id", USER);
        request.addHeader("X-User-Roles", "ALUMNO");
        request.addHeader("X-Service-Scopes", "MS");

        assertNull(authenticationSeenBy(request));
    }

    @Test
    void aServicePrincipalWithUserHeadersDoesNotAuthenticate() throws Exception {
        MockHttpServletRequest request = request("service", "X-Service-Id", "ranking-service");
        request.addHeader("X-Service-Scopes", "MS ranking:read");
        request.addHeader("X-User-Roles", "ADMIN");

        assertNull(authenticationSeenBy(request));
    }

    @Test
    void aUserPrincipalWithAServiceIdDoesNotAuthenticate() throws Exception {
        MockHttpServletRequest request = request("user", "X-User-Id", USER);
        request.addHeader("X-User-Roles", "ALUMNO");
        request.addHeader("X-Service-Id", "ranking-service");

        assertNull(authenticationSeenBy(request));
    }

    @Test
    void aServicePrincipalWithAUserIdDoesNotAuthenticate() throws Exception {
        MockHttpServletRequest request = request("service", "X-Service-Id", "ranking-service");
        request.addHeader("X-Service-Scopes", "MS ranking:read");
        request.addHeader("X-User-Id", USER);

        assertNull(authenticationSeenBy(request));
    }

    @Test
    void aServiceWithoutItsIdDoesNotAuthenticate() throws Exception {
        for (String serviceId : new String[] {null, "", "  "}) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("X-Principal-Type", "service");
            if (serviceId != null) {
                request.addHeader("X-Service-Id", serviceId);
            }
            request.addHeader("X-Service-Scopes", "MS");

            assertNull(authenticationSeenBy(request), "accepted service id: [" + serviceId + "]");
        }
    }

    @Test
    void theScopesOfThePlatformComeSeparatedByCommasAndKeepTheirName() throws Exception {
        MockHttpServletRequest request = request("service", "X-Service-Id", "engine-challenge-service");
        request.addHeader("X-Service-Scopes", "MS,accounting.account.read,accounting.reservation.write");

        assertEquals(java.util.List.of("ROLE_MS", "accounting.account.read", "accounting.reservation.write"),
                authenticationSeenBy(request).getAuthorities().stream()
                        .map(authority -> authority.getAuthority()).toList());
    }

    @Test
    void aScopeWrittenLikeARoleDoesNotAuthenticate() throws Exception {
        MockHttpServletRequest request = request("service", "X-Service-Id", "ranking-service");
        request.addHeader("X-Service-Scopes", "MS,ROLE_ADMIN");

        assertNull(authenticationSeenBy(request));
    }

    @Test
    void aServiceIdIsAClientIdNotAUuid() throws Exception {
        MockHttpServletRequest request = request("service", "X-Service-Id", "challenges-service");
        request.addHeader("X-Service-Scopes", "MS");

        assertEquals("challenges-service", authenticationSeenBy(request).getName());
    }

    @Test
    void aRejectedIdentityLogsItsCauseAndNeverTheHeaderValue() throws Exception {
        MockHttpServletRequest request = request("user", "X-User-Id", "not-a-uuid");
        request.addHeader("X-User-Roles", "ADMIN");

        try (LogCapture log = LogCapture.start(GatewayIdentityFilter.class, Level.WARN)) {
            authenticationSeenBy(request);

            assertEquals(1, log.messages().size());
            assertTrue(log.messages().get(0).contains("user id is not a UUID"), log.messages().get(0));
            assertFalse(log.messages().get(0).contains("not-a-uuid"), log.messages().get(0));
        }
    }

    @Test
    void aPersonWorksInsideTheOrganizationTheGatewayInjected() throws Exception {
        MockHttpServletRequest request = request("user", "X-User-Id", USER);
        request.addHeader("X-User-Roles", "STUDENT");
        request.addHeader(OrganizationContext.HEADER, TestOrganizations.OTHER);

        assertEquals(Optional.of(TestOrganizations.OTHER), organizationSeenBy(request));
        assertEquals(Optional.empty(), OrganizationContext.current());
    }

    @Test
    void aMalformedOrMissingOrganizationIsNeverAnOrganization() throws Exception {
        MockHttpServletRequest malformed = request("user", "X-User-Id", USER);
        malformed.addHeader("X-User-Roles", "STUDENT");
        malformed.addHeader(OrganizationContext.HEADER, "tup");
        MockHttpServletRequest missing = request("user", "X-User-Id", USER);
        missing.addHeader("X-User-Roles", "STUDENT");

        assertEquals(Optional.empty(), organizationSeenBy(malformed));
        assertEquals(Optional.empty(), organizationSeenBy(missing));
    }

    @Test
    void anUnauthenticatedRequestCarriesNoOrganizationAndAServiceCarriesTheHeaderOnly() throws Exception {
        MockHttpServletRequest service = request("service", "X-Service-Id", "ranking-service");
        service.addHeader("X-Service-Scopes", "MS");
        service.addHeader(OrganizationContext.HEADER, TestOrganizations.OTHER);
        MockHttpServletRequest anonymous = new MockHttpServletRequest();
        anonymous.addHeader(OrganizationContext.HEADER, TestOrganizations.OTHER);

        assertEquals(Optional.of(TestOrganizations.OTHER), organizationSeenBy(service));
        assertEquals(Optional.empty(), organizationSeenBy(anonymous));
    }

    private Optional<String> organizationSeenBy(MockHttpServletRequest request) throws Exception {
        AtomicReference<Optional<String>> organization = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (incoming, outgoing) ->
                organization.set(OrganizationContext.current()));
        return organization.get();
    }

    private Authentication authenticationSeenBy(MockHttpServletRequest request) throws Exception {
        AtomicReference<Authentication> authentication = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (incoming, outgoing) ->
                authentication.set(SecurityContextHolder.getContext().getAuthentication()));
        return authentication.get();
    }

    private MockHttpServletRequest request(String type, String idHeader, String id) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Principal-Type", type);
        request.addHeader(idHeader, id);
        return request;
    }
}
