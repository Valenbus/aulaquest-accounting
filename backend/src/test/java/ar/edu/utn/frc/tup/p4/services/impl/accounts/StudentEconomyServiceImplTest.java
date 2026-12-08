package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.authz.AuthzProperties;
import ar.edu.utn.frc.tup.p4.authz.DecisionLogger;
import ar.edu.utn.frc.tup.p4.authz.LegacyAuthorization;
import ar.edu.utn.frc.tup.p4.authz.PermissionCache;
import ar.edu.utn.frc.tup.p4.authz.PermissionEvaluator;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementEntry;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyWindow;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.MovementResource;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.StudentEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortLedgerTotals;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CourseEconomyRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CourseMovementsRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentEconomyAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The wallet of the authenticated student (docs/plan-paginacion-servidor.md, P4): always the
 * caller's account, the rows as the own histories show them, and the three own permissions.
 */
class StudentEconomyServiceImplTest {
    private static final String COHORT = "cohort-1";
    private static final String STUDENT = UUID.randomUUID().toString();
    private static final Instant NOW = Instant.parse("2026-11-21T12:00:00Z");
    private static final UUID ACCOUNT = UUID.randomUUID();

    private final CourseEconomyRepository economy = mock(CourseEconomyRepository.class);
    private final CourseMovementsRepository movements = mock(CourseMovementsRepository.class);
    private final AccountIdentityProvider identity = mock(AccountIdentityProvider.class);
    private final AuthzProperties authzProperties = new AuthzProperties();
    private final PermissionEvaluator permissions = new PermissionEvaluator(authzProperties,
            new PermissionCache(userId -> null, Clock.systemUTC(), authzProperties.getCache()),
            LegacyAuthorization.headerRoles(), new DecisionLogger());
    private final StudentEconomyServiceImpl service = new StudentEconomyServiceImpl(economy, movements, identity,
            permissions, authzProperties, mock(PlatformTransactionManager.class), Clock.fixed(NOW, ZoneOffset.UTC));

    @AfterEach
    void clearRequestContext() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void theMovementsAreAlwaysThoseOfTheCallerWhateverTheQuerySays() {
        actsAs("STUDENT");
        accountExists();
        CourseMovementsQuery asked = CourseMovementsQuery.of(0, 20, null, null, null, null,
                List.of(UUID.randomUUID().toString()));
        when(movements.count(eq(COHORT), any())).thenReturn(0L);
        when(movements.findPage(eq(COHORT), any())).thenReturn(List.of());

        service.myMovements(COHORT, asked);

        ArgumentCaptor<CourseMovementsQuery> read = ArgumentCaptor.forClass(CourseMovementsQuery.class);
        verify(movements).findPage(eq(COHORT), read.capture());
        assertEquals(Set.of(STUDENT), read.getValue().studentIds());
    }

    @Test
    void aRowComesWithoutWhoPerformedItAndAReversalWithoutItsReason() {
        actsAs("STUDENT");
        accountExists();
        LedgerEntryView reversal = new LedgerEntryView(UUID.randomUUID(), new BigDecimal("-10.00"),
                new BigDecimal("90.00"), CoinMovementType.COINS_REVERSAL, "attempt-1", "private reason", NOW, null,
                null);
        LedgerEntryView grant = new LedgerEntryView(UUID.randomUUID(), new BigDecimal("5.00"),
                new BigDecimal("100.00"), CoinMovementType.MANUAL_GRANT_CREDIT, "grant-1", "Participation", NOW,
                null, null);
        when(movements.count(eq(COHORT), any())).thenReturn(2L);
        when(movements.findPage(eq(COHORT), any())).thenReturn(List.of(
                new CourseMovementEntry(MovementResource.COINS, STUDENT, reversal, null, null, ActorRole.ADMIN,
                        UUID.randomUUID(), "undo:attempt-1"),
                new CourseMovementEntry(MovementResource.COINS, STUDENT, grant, null, null, ActorRole.PROFESSOR,
                        UUID.randomUUID(), null)));

        CourseMovementsPage page = service.myMovements(COHORT, CourseMovementsQuery.of(0, 20, null, null, null,
                null, null));

        assertEquals(2, page.totalElements());
        assertEquals(1, page.totalPages());
        CourseMovementEntry first = page.content().get(0);
        assertNull(first.requestedBy());
        assertNull(first.requestedByRole());
        assertNull(first.coins().description());
        assertEquals("undo:attempt-1", first.transactionRef());
        assertEquals("Participation", page.content().get(1).coins().description(), "a grant keeps its concept");
    }

    @Test
    void theSummaryAddsTheLedgersOfTheCallersAccount() {
        actsAs("STUDENT");
        accountExists();
        when(economy.sumAccountLedgers(ACCOUNT, null, null)).thenReturn(
                new CohortLedgerTotals(null, new BigDecimal("150.00"), new BigDecimal("30.00"), 1));

        StudentEconomySummaryResponse summary = service.mySummary(COHORT, new EconomyWindow(null, null));

        assertEquals(new StudentEconomySummaryResponse(COHORT, STUDENT, NOW, null, null, true,
                new BigDecimal("120.00"), new BigDecimal("20.00"), new BigDecimal("100.00"),
                new BigDecimal("150.00"), new BigDecimal("30.00"), 1, 2), summary);
    }

    @Test
    void withoutAnAccountYetItIsNotProvisionedLikeTheOwnState() {
        actsAs("STUDENT");
        when(economy.findStudentAccount(COHORT, STUDENT)).thenReturn(Optional.empty());

        assertThrows(AccountNotYetProvisionedException.class,
                () -> service.mySummary(COHORT, new EconomyWindow(null, null)));
        assertThrows(AccountNotYetProvisionedException.class, () -> service.myMovements(COHORT,
                CourseMovementsQuery.of(0, 20, null, null, null, null, null)));
        verifyNoInteractions(movements);
    }

    @Test
    void withoutTheLivesAndInventoryPermissionsNothingIsRead() {
        actsAs("PROFESSOR");

        assertThrows(AccountAccessDeniedException.class,
                () -> service.mySummary(COHORT, new EconomyWindow(null, null)));
        verifyNoInteractions(economy, movements);
    }

    private void actsAs(String role) {
        when(identity.currentActor()).thenReturn(new AuthenticatedActor(STUDENT, Set.of(role)));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Principal-Type", "user");
        request.addHeader("X-User-Id", STUDENT);
        request.addHeader("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID);
        request.addHeader("X-User-Roles", role);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private void accountExists() {
        when(economy.findStudentAccount(COHORT, STUDENT)).thenReturn(Optional.of(new StudentEconomyAccount(ACCOUNT,
                true, new BigDecimal("120.00"), new BigDecimal("20.00"), 2)));
    }
}
