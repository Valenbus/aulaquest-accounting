package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantTarget;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesQuery;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CourseBalancesRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantProperties;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CourseBalanceServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CourseBalanceServiceImplTest {
    private static final String COURSE = "course-1";
    private static final Set<ActorRole> ROLES = Set.of(ActorRole.ADMIN, ActorRole.PROFESSOR);

    private final AccountIdentityProvider identity = mock(AccountIdentityProvider.class);
    private final AccountAuthorizationService authorization = mock(AccountAuthorizationService.class);
    private final CourseBalancesRepository repository = mock(CourseBalancesRepository.class);
    private final AuthenticatedActor actor = new AuthenticatedActor("33333333-3333-4333-8333-333333333333",
            Set.of("PROFESSOR"));
    private CourseBalanceServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new CourseBalanceServiceImpl(identity, authorization,
                new CoinGrantProperties(ROLES, Set.of(CoinGrantTarget.SINGLE), true, null), repository,
                mock(PlatformTransactionManager.class));
        when(identity.currentActor()).thenReturn(actor);
    }

    @Test
    void readsThePageWithTheAuthorizationOfTheGrants() {
        CourseBalancesQuery query = CourseBalancesQuery.of(0, 10, null, null);
        when(repository.count(COURSE, query)).thenReturn(25L);
        when(repository.findPage(COURSE, query)).thenReturn(List.of());

        CourseBalancesPage page = service.balances(COURSE, query);

        assertEquals(25L, page.totalElements());
        assertEquals(3, page.totalPages());
        verify(authorization).authorizeCoinGrant(actor, COURSE, ROLES);
    }

    @Test
    void whoMayNotMoveCoinsInTheCohortReadsNothing() {
        doThrow(new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN))
                .when(authorization).authorizeCoinGrant(any(), anyString(), any());

        assertThrows(AccountAccessDeniedException.class,
                () -> service.balances(COURSE, CourseBalancesQuery.of(0, 10, null, null)));
        verifyNoInteractions(repository);
    }
}
