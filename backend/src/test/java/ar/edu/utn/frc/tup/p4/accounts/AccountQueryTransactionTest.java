package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingPageQuery;
import ar.edu.utn.frc.tup.p4.mapper.accounts.AccountResponseMapper;
import ar.edu.utn.frc.tup.p4.repositories.accounts.AccountValues;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountQueryServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/** Remote authorization never holds a connection; account reads use a short read-only transaction. */
@SpringJUnitConfig(AccountQueryTransactionTest.Config.class)
class AccountQueryTransactionTest {
    private static final AuthenticatedActor ACTOR = new AuthenticatedActor("ranking-service", Set.of());
    private static final AccountKey KEY = new AccountKey("student", "cohort");

    private final AccountQueryService service;
    private final StudentAccountRepository repository;
    private final AccountIdentityProvider identity;
    private final AccountAuthorizationService authorization;
    private final PlatformTransactionManager transactions;

    @Autowired
    AccountQueryTransactionTest(AccountQueryService accountQueryService,
                                StudentAccountRepository accountRepository,
                                AccountIdentityProvider actorProvider,
                                AccountAuthorizationService accountAuthorization,
                                PlatformTransactionManager transactionManager) {
        this.service = accountQueryService;
        this.repository = accountRepository;
        this.identity = actorProvider;
        this.authorization = accountAuthorization;
        this.transactions = transactionManager;
    }

    @BeforeEach
    void resetCollaborators() {
        reset(repository, identity, authorization);
        when(identity.currentActor()).thenReturn(ACTOR);
    }

    @Test
    void rankingAuthorizesWithoutTransactionAndReadsInsideReadOnlyTransaction() {
        assertAuthorizationRunsWithoutTransaction();
        when(repository.findRankingValues("cohort", 0, 20)).thenAnswer(invocation -> {
            assertReadOnlyTransaction();
            return List.of();
        });

        insideOuterTransaction(() -> service.getRankingSummary("cohort", new RankingPageQuery(0, 20)));
    }

    @Test
    void publicDetailAuthorizesWithoutTransactionAndReadsInsideReadOnlyTransaction() {
        assertAuthorizationRunsWithoutTransaction();
        when(repository.findValues(KEY)).thenAnswer(invocation -> {
            assertReadOnlyTransaction();
            return Optional.of(new AccountValues(BigDecimal.TEN, BigDecimal.ZERO, 3, 0, 0, true));
        });

        insideOuterTransaction(() -> service.getPublicDetail(KEY));
    }

    private void assertAuthorizationRunsWithoutTransaction() {
        doAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        }).when(authorization).authorizeRanking(any(), any());
    }

    private void assertReadOnlyTransaction() {
        assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
        assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
    }

    private void insideOuterTransaction(Runnable query) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            query.run();
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
        });
    }

    @Configuration
    @EnableTransactionManagement
    static class Config {
        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource("jdbc:h2:mem:account-query-transaction;DB_CLOSE_DELAY=-1", "sa", "");
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        StudentAccountRepository repository() {
            return mock(StudentAccountRepository.class);
        }

        @Bean
        AccountIdentityProvider identity() {
            return mock(AccountIdentityProvider.class);
        }

        @Bean
        AccountAuthorizationService authorization() {
            return mock(AccountAuthorizationService.class);
        }

        @Bean
        LifeParametersProvider lifeParameters() {
            return mock(LifeParametersProvider.class);
        }

        @Bean
        AccountQueryAudit audit() {
            return mock(AccountQueryAudit.class);
        }

        @Bean
        AccountQueryService accountQueryService(StudentAccountRepository repository,
                                                AccountIdentityProvider identity,
                                                AccountAuthorizationService authorization,
                                                LifeParametersProvider lifeParameters,
                                                AccountQueryAudit audit,
                                                PlatformTransactionManager transactions) {
            return new AccountQueryServiceImpl(repository, identity, authorization, new AccountResponseMapper(),
                    lifeParameters, audit, transactions);
        }
    }
}
