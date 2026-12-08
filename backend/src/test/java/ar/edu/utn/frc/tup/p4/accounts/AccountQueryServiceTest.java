package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountPublicDetail;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReadOperation;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountStateResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingPageQuery;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.mapper.accounts.AccountResponseMapper;
import ar.edu.utn.frc.tup.p4.repositories.accounts.AccountRankingValues;
import ar.edu.utn.frc.tup.p4.repositories.accounts.AccountValues;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountQueryServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Query behavior and authorization boundary tested independently of a database. */
@ExtendWith(MockitoExtension.class)
class AccountQueryServiceTest {
    @Mock
    private StudentAccountRepository repository;
    @Mock
    private AccountIdentityProvider identity;
    @Mock
    private AccountAuthorizationService authorization;
    @Mock
    private LifeParametersProvider lifeParameters;
    @Mock
    private AccountQueryAudit audit;
    @Mock
    private PlatformTransactionManager transactions;
    @Mock
    private TransactionStatus transactionStatus;
    private AccountQueryServiceImpl service;
    private final AuthenticatedActor actor = new AuthenticatedActor("452", Set.of("STUDENT"));
    private final AccountKey key = new AccountKey("452", "125");

    @BeforeEach
    void setUp() {
        lenient().when(transactions.getTransaction(any())).thenReturn(transactionStatus);
        service = new AccountQueryServiceImpl(repository, identity, authorization, new AccountResponseMapper(),
                lifeParameters, audit, transactions);
    }

    @Test
    void ownStateUsesAuthenticatedIdentityAndAuthorizesBeforeReading() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.of(values("1200.00", "100.25", true)));
        when(lifeParameters.forCohort(key.courseCohortId())).thenReturn(new LifeParameters(2, 3, 5));
        AccountStateResponse response = service.getMyState("125");
        assertEquals(new BigDecimal("1099.75"), response.availableBalance());
        assertEquals(new BigDecimal("1200.00"), response.totalBalance());
        assertEquals(new BigDecimal("100.25"), response.reservedBalance());
        assertEquals(5, response.maxLives());
        assertTrue(response.isActive());
        InOrder order = inOrder(identity, authorization, repository);
        order.verify(identity).currentActor();
        order.verify(authorization).authorizeAccount(actor, key, AccountReadOperation.OWN_STATE);
        order.verify(repository).findValues(key);
    }

    @Test
    void stateExposesTheEffectiveGlobalMaximum() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.of(values("0.00", "0.00", true)));
        when(lifeParameters.forCohort(key.courseCohortId())).thenReturn(new LifeParameters(2, 3, 5));
        assertEquals(5, service.getMyState("125").maxLives());
        assertEquals(5, service.getStateForStaff(key).maxLives());
    }

    @Test
    void missingLifeParametersAreNotReplacedByAnInventedMaximum() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.of(values("0.00", "0.00", true)));
        when(lifeParameters.forCohort(key.courseCohortId())).thenThrow(new LifeParametersUnavailableException());
        assertThrows(LifeParametersUnavailableException.class, () -> service.getMyState("125"));
    }

    @Test
    void negativeAndInactiveStateIsReturnedWithoutClampingOrFiltering() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.of(values("-10.01", "0.00", false)));
        when(lifeParameters.forCohort(key.courseCohortId())).thenReturn(new LifeParameters(2, 3, 5));
        AccountStateResponse response = service.getStateForStaff(key);
        assertEquals(new BigDecimal("-10.01"), response.availableBalance());
        assertFalse(response.isActive());
        verify(authorization).authorizeAccount(actor, key, AccountReadOperation.STAFF_STATE);
    }

    @Test
    void authorizedStudentWithInactiveAccountGetsConflictBeforeLoadingLifeParameters() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.of(values("1200.00", "100.25", false)));

        assertThrows(AccountInactiveException.class, () -> service.getMyState("125"));

        InOrder order = inOrder(identity, authorization, repository);
        order.verify(identity).currentActor();
        order.verify(authorization).authorizeAccount(actor, key, AccountReadOperation.OWN_STATE);
        order.verify(repository).findValues(key);
        verifyNoInteractions(lifeParameters);
    }

    @Test
    void zeroAccountIsNotTreatedAsMissing() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.of(values("0.00", "0.00", true)));
        when(lifeParameters.forCohort(key.courseCohortId())).thenReturn(new LifeParameters(2, 3, 5));
        AccountStateResponse response = service.getMyState("125");
        assertEquals(BigDecimal.ZERO.setScale(2), response.availableBalance());
        assertEquals(0, response.currentLives());
    }

    @Test
    void missingAccountUsesTheCanonicalExceptionWithCohortIdentity() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.empty());
        AccountNotFoundException error = assertThrows(AccountNotFoundException.class,
                () -> service.getStateForStaff(key));
        assertEquals("452", error.getStudentId());
        assertEquals("125", error.getCourseCohortId());
    }

    @Test
    void enrolledStudentWithoutAccountReceivesProvisioningCode() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.empty());
        assertThrows(AccountNotYetProvisionedException.class, () -> service.getMyState("125"));
        verifyNoInteractions(lifeParameters);
    }

    @Test
    void authorizedStudentWithoutAccountDoesNotRepeatTheMembershipLookup() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.empty());
        assertThrows(AccountNotYetProvisionedException.class, () -> service.getMyState("125"));
        verify(authorization).authorizeAccount(actor, key, AccountReadOperation.OWN_STATE);
        verifyNoInteractions(lifeParameters);
    }

    @Test
    void rankingDerivesNeverLostAndQueriesOnlyTheRequestedCohort() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findRankingValues("125", 0, 2)).thenReturn(List.of(
                new AccountRankingValues("452", 0), new AccountRankingValues("453", 3)));
        RankingAccountPage page = service.getRankingSummary("125", new RankingPageQuery(0, 2));
        List<RankingAccountSummary> summaries = page.content();
        assertTrue(summaries.get(0).neverLostALife());
        assertFalse(summaries.get(1).neverLostALife());
        assertFalse(page.hasNext());
        InOrder order = inOrder(authorization, repository);
        order.verify(authorization).authorizeRanking(actor, "125");
        order.verify(repository).findRankingValues("125", 0, 2);
    }

    @Test
    void authorizedEmptyCohortReturnsAnEmptyCollection() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findRankingValues("125", 0, 500)).thenReturn(List.of());
        assertTrue(service.getRankingSummary("125", new RankingPageQuery(0, 500)).content().isEmpty());
        verify(authorization).authorizeRanking(actor, "125");
    }

    @Test
    void rankingKeepsOnlyRequestedRowsAndSignalsNextPage() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findRankingValues("125", 1, 2)).thenReturn(List.of(
                new AccountRankingValues("452", 0), new AccountRankingValues("453", 3),
                new AccountRankingValues("454", 1)));

        RankingAccountPage page = service.getRankingSummary("125", new RankingPageQuery(1, 2));

        assertEquals(List.of("452", "453"), page.content().stream().map(RankingAccountSummary::studentId).toList());
        assertTrue(page.hasNext());
        assertEquals(1, page.page());
        assertEquals(2, page.size());
    }

    @ParameterizedTest
    @EnumSource(AccountReadOperation.class)
    void deniedOperationCannotReadAnyAccountData(AccountReadOperation operation) {
        when(identity.currentActor()).thenReturn(actor);
        doThrow(new AccountAccessDeniedException(AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE))
                .when(authorization).authorizeAccount(actor, key, operation);
        assertThrows(AccountAccessDeniedException.class, () -> invoke(operation));
        verifyNoInteractions(repository, lifeParameters);
    }

    @Test
    void rankingDenialDoesNotBecomeAnEmptySuccessfulResponse() {
        when(identity.currentActor()).thenReturn(actor);
        doThrow(new AccountAccessDeniedException(AccountAccessDeniedException.Reason.POLICY_UNAVAILABLE))
                .when(authorization).authorizeRanking(actor, "125");
        assertThrows(AccountAccessDeniedException.class,
                () -> service.getRankingSummary("125", new RankingPageQuery(0, 500)));
        verifyNoInteractions(repository);
    }

    @Test
    void missingIdentityStopsBeforeAuthorizationAndPersistence() {
        when(identity.currentActor()).thenThrow(new AccountAccessDeniedException(AccountAccessDeniedException.Reason.UNAUTHENTICATED));
        assertThrows(AccountAccessDeniedException.class, () -> service.getMyState("125"));
        verifyNoInteractions(authorization, repository);
    }

    @Test
    void malformedInputsAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> service.getRankingSummary(" ", new RankingPageQuery(0, 500)));
        assertThrows(IllegalArgumentException.class,
                () -> service.getRankingSummary(null, new RankingPageQuery(0, 500)));
        assertThrows(NullPointerException.class, () -> service.getStateForStaff(null));
        verifyNoInteractions(repository);
    }

    @Test
    void staffQueryIsAuditedOnceTheStateIsRead() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.of(values("0.00", "0.00", true)));
        when(lifeParameters.forCohort(key.courseCohortId())).thenReturn(new LifeParameters(2, 3, 5));
        service.getStateForStaff(key);
        verify(audit).succeeded(actor, key);
        verify(audit, never()).rejected(any(), any(), any());
    }

    @Test
    void deniedStaffQueryIsAuditedWithTheDenialReason() {
        when(identity.currentActor()).thenReturn(actor);
        doThrow(new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN))
                .when(authorization).authorizeAccount(actor, key, AccountReadOperation.STAFF_STATE);
        assertThrows(AccountAccessDeniedException.class, () -> service.getStateForStaff(key));
        verify(audit).rejected(actor, key, AccountAccessDeniedException.Reason.FORBIDDEN);
        verify(audit, never()).succeeded(any(), any());
    }

    @Test
    void staffQueryWithoutPar12IsAuditedAsPolicyUnavailable() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.of(values("0.00", "0.00", true)));
        when(lifeParameters.forCohort(key.courseCohortId())).thenThrow(new LifeParametersUnavailableException());
        assertThrows(LifeParametersUnavailableException.class, () -> service.getStateForStaff(key));
        verify(audit).rejected(actor, key, AccountAccessDeniedException.Reason.POLICY_UNAVAILABLE);
        verify(audit, never()).succeeded(any(), any());
    }

    @Test
    void staffQueryOfMissingAccountIsAuditedAsNotFound() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.empty());
        assertThrows(AccountNotFoundException.class, () -> service.getStateForStaff(key));
        verify(audit).rejected(actor, key, AccountQueryAudit.ACCOUNT_NOT_FOUND);
    }

    @Test
    void ownStateIsNotAudited() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.of(values("0.00", "0.00", true)));
        when(lifeParameters.forCohort(key.courseCohortId())).thenReturn(new LifeParameters(2, 3, 5));
        service.getMyState("125");
        verifyNoInteractions(audit);
    }

    @Test
    void thePublicDetailPassesThroughTheSameGateAsTheRanking() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.of(
                new AccountValues(new BigDecimal("850.00"), new BigDecimal("50.00"), 2, 1, 1, true)));

        AccountPublicDetail detail = service.getPublicDetail(key);

        verify(authorization).authorizeRanking(actor, "125");
        // El total, no el disponible: no se le resta lo reservado.
        assertEquals(new BigDecimal("850.00"), detail.totalBalance());
        assertEquals(2, detail.currentLives());
        assertEquals(1, detail.totalLivesLost());
        assertFalse(detail.neverLostALife());
    }

    @Test
    void aStudentWhoNeverLostALifeCarriesTheFlag() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.of(values("0.00", "0.00", true)));

        assertTrue(service.getPublicDetail(key).neverLostALife());
    }

    @Test
    void anInactiveAccountHasNoRowInTheRanking() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.of(values("10.00", "0.00", false)));

        // El resumen masivo filtra las inactivas: su fila no existe.
        assertThrows(AccountNotFoundException.class, () -> service.getPublicDetail(key));
    }

    @Test
    void aMissingAccountHasNoPublicDetailEither() {
        when(identity.currentActor()).thenReturn(actor);
        when(repository.findValues(key)).thenReturn(Optional.empty());

        assertThrows(AccountNotFoundException.class, () -> service.getPublicDetail(key));
    }

    @Test
    void aDeniedPublicDetailNeverReadsTheAccount() {
        when(identity.currentActor()).thenReturn(actor);
        doThrow(new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN))
                .when(authorization).authorizeRanking(actor, "125");

        assertThrows(AccountAccessDeniedException.class, () -> service.getPublicDetail(key));
        verifyNoInteractions(repository);
    }

    private AccountValues values(String total, String reserved, boolean active) {
        return new AccountValues(new BigDecimal(total), new BigDecimal(reserved), 0, 0, 0, active);
    }

    private void invoke(AccountReadOperation operation) {
        switch (operation) {
            case OWN_STATE -> service.getMyState("125");
            case STAFF_STATE -> service.getStateForStaff(key);
            default -> throw new IllegalArgumentException("Unexpected operation");
        }
    }
}
