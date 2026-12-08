package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesFilter;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesQuery;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOrganizationPolicyResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantTarget;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinGrantEntriesRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantLimits;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantProperties;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinGrantOrganizationServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinGrantVoider;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CoinGrantOrganizationServiceImplTest {
    private final AccountIdentityProvider identity = mock(AccountIdentityProvider.class);
    private final AccountAuthorizationService authorization = mock(AccountAuthorizationService.class);
    private final CoinGrantLimits limits = mock(CoinGrantLimits.class);
    private final CoinGrantEntriesRepository entries = mock(CoinGrantEntriesRepository.class);
    private final AuditLogger audit = mock(AuditLogger.class);
    private final CoinGrantVoider voider = mock(CoinGrantVoider.class);
    private final AuthenticatedActor actor = new AuthenticatedActor("33333333-3333-4333-8333-333333333333",
            Set.of("ADMIN"));
    private CoinGrantOrganizationServiceImpl service;

    private CoinGrantOrganizationServiceImpl service(Set<ActorRole> allowedRoles) {
        return new CoinGrantOrganizationServiceImpl(identity, authorization,
                new CoinGrantProperties(allowedRoles, Set.of(CoinGrantTarget.SINGLE), true, null), limits, entries,
                audit, voider);
    }

    @BeforeEach
    void setUp() {
        service = service(Set.of(ActorRole.ADMIN, ActorRole.PROFESSOR));
        when(identity.currentActor()).thenReturn(actor);
        when(limits.maxAmount()).thenReturn(new BigDecimal("500"));
    }

    @Test
    void listsTheGrantsOfTheOrganizationOfTheRequestWithItsTotal() {
        CoinGrantEntriesQuery query = CoinGrantEntriesQuery.of(0, 10, null, null, CoinGrantEntriesFilter.NONE);
        when(entries.count(TestOrganizations.TEST_ORGANIZATION_ID, query)).thenReturn(21L);
        when(entries.findPage(TestOrganizations.TEST_ORGANIZATION_ID, query)).thenReturn(List.of());

        CoinGrantEntriesPage page;
        try (OrganizationContext.Scope scope = OrganizationContext.open(TestOrganizations.TEST_ORGANIZATION_ID)) {
            page = service.entries(query);
        }

        assertEquals(21L, page.totalElements());
        assertEquals(3, page.totalPages());
        verify(authorization).authorizePlatformAdmin(actor);
        verify(audit).record(any());
    }

    @Test
    void anyoneButAnAdminReadsNothing() {
        doThrow(new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN))
                .when(authorization).authorizePlatformAdmin(actor);
        CoinGrantEntriesQuery query = CoinGrantEntriesQuery.of(0, 10, null, null, CoinGrantEntriesFilter.NONE);

        assertThrows(AccountAccessDeniedException.class, () -> service.entries(query));
        assertThrows(AccountAccessDeniedException.class, () -> service.policy());
        verifyNoInteractions(entries);
    }

    @Test
    void thePolicyOfTheOrganizationIsThatOfACohortAndTheAdminMayVoid() {
        CoinGrantOrganizationPolicyResponse policy = service.policy();

        assertEquals(Set.of(CoinGrantTarget.SINGLE), policy.allowedTargets());
        assertEquals(0, new BigDecimal("500").compareTo(policy.maxAmount()));
        assertFalse(policy.concepts().isEmpty());
        assertTrue(policy.canVoid());
    }

    @Test
    void anAdminWhoMayNotMakeGrantsIsRefusedThePolicy() {
        CoinGrantOrganizationServiceImpl professorsOnly = service(Set.of(ActorRole.PROFESSOR));

        AccountAccessDeniedException denied = assertThrows(AccountAccessDeniedException.class,
                professorsOnly::policy);
        assertEquals(AccountAccessDeniedException.Reason.FORBIDDEN, denied.getReason());
        verify(authorization).authorizePlatformAdmin(eq(actor));
    }
}
