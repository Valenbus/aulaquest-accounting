package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesQuery;
import ar.edu.utn.frc.tup.p4.repositories.coins.CourseBalancesRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantProperties;
import ar.edu.utn.frc.tup.p4.services.coins.CourseBalanceService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;

/**
 * Coins of the accounts of a cohort, with the same authorization as the manual grants: a PROFESSOR
 * assigned to the cohort or an ADMIN of its organization, as {@code app.coins.grant.allowed-roles}
 * says. The authorization asks Courses, so it runs before the transaction.
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
@Service
@ConditionalOnProperty(name = "app.coins.grant.enabled", havingValue = "true")
public class CourseBalanceServiceImpl implements CourseBalanceService {

    /** Who is calling, from the identity the Gateway verified. */
    private final AccountIdentityProvider identity;
    /** Decides who may do it. */
    private final AccountAuthorizationService authorization;
    /** What is enabled. */
    private final CoinGrantProperties properties;
    /** Reads the accounts. */
    private final CourseBalancesRepository repository;
    /** The page and its total in one snapshot. */
    private final TransactionTemplate snapshot;

    /**
     * Builds the service.
     * @param identityProvider who is calling
     * @param grantPolicy who may do it
     * @param grantProperties what is enabled
     * @param balancesRepository reads the accounts
     * @param transactions transaction manager of the snapshot
     */
    public CourseBalanceServiceImpl(AccountIdentityProvider identityProvider, AccountAuthorizationService grantPolicy,
                                    CoinGrantProperties grantProperties, CourseBalancesRepository balancesRepository,
                                    PlatformTransactionManager transactions) {
        this.identity = identityProvider;
        this.authorization = grantPolicy;
        this.properties = grantProperties;
        this.repository = balancesRepository;
        this.snapshot = new TransactionTemplate(transactions);
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /** {@inheritDoc} */
    @Override
    public CourseBalancesPage balances(String courseId, CourseBalancesQuery query) {
        Objects.requireNonNull(query, "query");
        authorization.authorizeCoinGrant(identity.currentActor(), courseId, properties.allowedRoles());
        CourseBalancesPage page = snapshot.execute(transaction -> {
            long total = repository.count(courseId, query);
            return new CourseBalancesPage(repository.findPage(courseId, query), query.page(), query.size(), total,
                    (int) ((total + query.size() - 1) / query.size()));
        });
        return Objects.requireNonNull(page, "balances");
    }
}
