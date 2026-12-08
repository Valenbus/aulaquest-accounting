package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountPublicDetail;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReadOperation;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountStateResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingPageQuery;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.BlankIdentifierException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.mapper.accounts.AccountResponseMapper;
import ar.edu.utn.frc.tup.p4.repositories.accounts.AccountValues;
import ar.edu.utn.frc.tup.p4.repositories.accounts.AccountRankingValues;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Objects;

/** Read-only queries; enabled explicitly once real identity and authorization beans are supplied. */
@Service
@ConditionalOnProperty(prefix = "app.accounts", name = "queries-enabled", havingValue = "true")
@Transactional(readOnly = true)
public class AccountQueryServiceImpl implements AccountQueryService {
    /** Account-owned projections, never another module's repositories. */
    private final StudentAccountRepository repository;
    /** Actual verified identity adapter; no production fallback. */
    private final AccountIdentityProvider identityProvider;
    /** Resource policies supplied by the security delivery. */
    private final AccountAuthorizationService authorization;
    /** Account-specific scalar response mapping. */
    private final AccountResponseMapper mapper;
    /** Effective PAR-12 of the cohort, from Courses; maxLives is configuration, not account state. */
    private final LifeParametersProvider lifeParameters;
    /** Audit line of the staff query. */
    private final AccountQueryAudit audit;
    /** Short read-only transaction used only after remote authorization finishes. */
    private final TransactionTemplate readOnly;

    /**
     * Builds the short read transaction separately from the remote authorization.
     */
    @Autowired
    public AccountQueryServiceImpl(StudentAccountRepository accountRepository,
                                   AccountIdentityProvider actorProvider,
                                   AccountAuthorizationService accountAuthorization,
                                   AccountResponseMapper responseMapper,
                                   LifeParametersProvider parametersProvider,
                                   AccountQueryAudit queryAudit,
                                   PlatformTransactionManager transactions) {
        this.repository = accountRepository;
        this.identityProvider = actorProvider;
        this.authorization = accountAuthorization;
        this.mapper = responseMapper;
        this.lifeParameters = parametersProvider;
        this.audit = queryAudit;
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
    }

    /** {@inheritDoc} */
    @Override
    // Without a transaction: Courses (authorization and PAR-12) answers with no connection held.
    // Each read takes and returns its own (open-in-view is off), and none locks anything.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AccountStateResponse getMyState(String courseCohortId) {
        AuthenticatedActor actor = identityProvider.currentActor();
        AccountKey key = new AccountKey(actor.subjectId(), courseCohortId);
        authorization.authorizeAccount(actor, key, AccountReadOperation.OWN_STATE);
        AccountValues values = repository.findValues(key).orElse(null);
        if (values == null) {
            throw new AccountNotYetProvisionedException();
        }
        if (!values.active()) {
            throw new AccountInactiveException();
        }
        return mapper.state(values, lifeParameters.forCohort(key.courseCohortId()).maxLives());
    }

    /** {@inheritDoc} */
    @Override
    // Same as getMyState: no transaction while Courses answers.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AccountStateResponse getStateForStaff(AccountKey key) {
        Objects.requireNonNull(key, "key");
        AuthenticatedActor actor = identityProvider.currentActor();
        AccountStateResponse response;
        try {
            authorization.authorizeAccount(actor, key, AccountReadOperation.STAFF_STATE);
            response = state(key);
        } catch (AccountAccessDeniedException exception) {
            audit.rejected(actor, key, exception.getReason());
            throw exception;
        } catch (AccountNotFoundException exception) {
            audit.rejected(actor, key, AccountQueryAudit.ACCOUNT_NOT_FOUND);
            throw exception;
        } catch (LifeParametersUnavailableException exception) {
            audit.rejected(actor, key, AccountAccessDeniedException.Reason.POLICY_UNAVAILABLE);
            throw exception;
        }
        audit.succeeded(actor, key);
        return response;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RankingAccountPage getRankingSummary(String courseCohortId, RankingPageQuery query) {
        Objects.requireNonNull(query, "query");
        if (courseCohortId == null || courseCohortId.isBlank()) {
            throw BlankIdentifierException.forCohort();
        }
        AuthenticatedActor actor = identityProvider.currentActor();
        authorization.authorizeRanking(actor, courseCohortId);
        List<AccountRankingValues> rows = readOnly.execute(
                status -> repository.findRankingValues(courseCohortId, query.page(), query.size()));
        boolean hasNext = rows.size() > query.size();
        List<RankingAccountSummary> content = rows.subList(0, Math.min(rows.size(), query.size()))
                .stream().map(mapper::ranking).toList();
        return new RankingAccountPage(content, query.page(), query.size(), hasNext);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AccountPublicDetail getPublicDetail(AccountKey key) {
        Objects.requireNonNull(key, "key");
        AuthenticatedActor actor = identityProvider.currentActor();
        // Misma puerta que el resumen masivo: es la fila de ese mismo ranking.
        authorization.authorizeRanking(actor, key.courseCohortId());
        AccountValues values = readOnly.execute(status -> values(key));
        if (!values.active()) {
            // El masivo filtra las inactivas, asi que su fila no existe.
            throw new AccountNotFoundException(key.studentId(), key.courseCohortId());
        }
        return mapper.publicDetail(values);
    }

    private AccountStateResponse state(AccountKey key) {
        AccountValues values = values(key);
        return mapper.state(values, lifeParameters.forCohort(key.courseCohortId()).maxLives());
    }

    private AccountValues values(AccountKey key) {
        return repository.findValues(key)
                .orElseThrow(() -> new AccountNotFoundException(key.studentId(), key.courseCohortId()));
    }
}
