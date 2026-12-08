package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.controllers.CoinsReconciliationController;
import ar.edu.utn.frc.tup.p4.controllers.lives.LivesReconciliationController;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.CohortReportGuard;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CohortReportGuardTest {
    private static final String COHORT = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

    private final AccountAuthorizationService authorization = mock(AccountAuthorizationService.class);
    private final AccountIdentityProvider identity = mock(AccountIdentityProvider.class);
    private final AuthenticatedActor admin = new AuthenticatedActor("admin-1", Set.of("ADMIN"));
    private final CohortReportGuard guard = new CohortReportGuard(authorization, identity);
    private final BalanceReconciliationService coins = mock(BalanceReconciliationService.class);
    private final LivesReconciliationService lives = mock(LivesReconciliationService.class);

    @Test
    void guardChecksTheCohortWithTheVerifiedActor() {
        when(identity.currentActor()).thenReturn(admin);

        guard.requireInOrganization(COHORT);

        verify(authorization).authorizeCohortInOrganization(admin, COHORT);
    }

    @Test
    void coinsReportOfAForeignCohortIsRefusedBeforeReconciling() {
        when(identity.currentActor()).thenReturn(admin);
        doThrow(new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN))
                .when(authorization).authorizeCohortInOrganization(admin, COHORT);
        CoinsReconciliationController controller = new CoinsReconciliationController(coins, provider(guard));

        AccountAccessDeniedException denied = assertThrows(AccountAccessDeniedException.class,
                () -> controller.cohortReport(COHORT, 200));

        assertEquals(AccountAccessDeniedException.Reason.FORBIDDEN, denied.getReason());
        verifyNoInteractions(coins);
    }

    @Test
    void livesReportOfAForeignCohortIsRefusedBeforeReconciling() {
        when(identity.currentActor()).thenReturn(admin);
        doThrow(new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN))
                .when(authorization).authorizeCohortInOrganization(admin, COHORT);
        LivesReconciliationController controller = new LivesReconciliationController(lives, provider(guard));

        assertThrows(AccountAccessDeniedException.class, () -> controller.cohortReport(COHORT, 200));

        verifyNoInteractions(lives);
    }

    @Test
    void reportsOfACohortOfTheOrganizationAreServed() {
        when(identity.currentActor()).thenReturn(admin);
        new CoinsReconciliationController(coins, provider(guard)).cohortReport(COHORT, 50);
        new LivesReconciliationController(lives, provider(guard)).cohortReport(COHORT, 50);

        verify(coins).requestCohortReport(COHORT, 50);
        verify(lives).requestCohortReport(COHORT, 50);
    }

    @Test
    void withoutTheCoursesLookupsTheReportsAreServedAsBefore() {
        new CoinsReconciliationController(coins, provider(null)).cohortReport(COHORT, 50);
        new LivesReconciliationController(lives, provider(null)).cohortReport(COHORT, 50);

        verify(coins).requestCohortReport(COHORT, 50);
        verify(lives).requestCohortReport(COHORT, 50);
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<CohortReportGuard> provider(CohortReportGuard guard) {
        ObjectProvider<CohortReportGuard> provider = mock(ObjectProvider.class);
        doAnswer(invocation -> {
            if (guard != null) {
                invocation.<java.util.function.Consumer<CohortReportGuard>>getArgument(0).accept(guard);
            }
            return null;
        }).when(provider).ifAvailable(any());
        return provider;
    }
}
