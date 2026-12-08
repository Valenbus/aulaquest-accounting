package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.authz.AuthzIdentity;
import ar.edu.utn.frc.tup.p4.authz.AuthzProperties;
import ar.edu.utn.frc.tup.p4.authz.PermissionDeniedException;
import ar.edu.utn.frc.tup.p4.authz.PermissionEvaluator;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementEntry;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyWindow;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.StudentEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesLedgerEntryView;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.BlankIdentifierException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortLedgerTotals;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CourseEconomyRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CourseMovementsRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentEconomyAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentEconomyService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.Objects;

/**
 * The wallet of the authenticated student, read in one snapshot. Like the three own histories it
 * replaces on the screen, it asks Courses nothing: the account is the caller's, found by the
 * platform identity and the cohort, and an inactive account is still readable. The route carries
 * the coins permission; the lives and inventory ones are checked here, because the list shows
 * those ledgers too.
 */
@Service
@ConditionalOnProperty(prefix = "app.accounts", name = "queries-enabled", havingValue = "true")
public class StudentEconomyServiceImpl implements StudentEconomyService {

    /** Role that stands in for the own permissions while authz is off. */
    private static final String[] LEGACY_STUDENT_ROLES = {PlatformRoles.STUDENT};

    /** Account values and ledger sums; only the account of the caller is read. */
    private final CourseEconomyRepository economy;
    /** Movements of a cohort, narrowed to the caller. */
    private final CourseMovementsRepository movements;
    /** Verified identity adapter. */
    private final AccountIdentityProvider identityProvider;
    /** Checks the lives and inventory permissions of the caller. */
    private final PermissionEvaluator permissionEvaluator;
    /** Trusted Gateway header names used to build the current authorization identity. */
    private final AuthzProperties authzProperties;
    /** One snapshot for the page and its total, or the account and its sums. */
    private final TransactionTemplate snapshot;
    /** Clock of generated_at. */
    private final Clock clock;

    /**
     * Production constructor, with the UTC clock.
     * @param economyRepository account values and ledger sums
     * @param movementsRepository movements of a cohort
     * @param identity verified identity adapter
     * @param permissions permission evaluator of the authz-starter
     * @param properties authz-starter properties
     * @param transactions transaction manager of the snapshot
     */
    @Autowired
    public StudentEconomyServiceImpl(CourseEconomyRepository economyRepository,
                                     CourseMovementsRepository movementsRepository, AccountIdentityProvider identity,
                                     PermissionEvaluator permissions, AuthzProperties properties,
                                     PlatformTransactionManager transactions) {
        this(economyRepository, movementsRepository, identity, permissions, properties, transactions,
                Clock.systemUTC());
    }

    /** Test constructor, with a fixed clock. */
    StudentEconomyServiceImpl(CourseEconomyRepository economyRepository, CourseMovementsRepository movementsRepository,
                              AccountIdentityProvider identity, PermissionEvaluator permissions,
                              AuthzProperties properties, PlatformTransactionManager transactions,
                              Clock generatedAtClock) {
        this.economy = economyRepository;
        this.movements = movementsRepository;
        this.identityProvider = identity;
        this.permissionEvaluator = permissions;
        this.authzProperties = properties;
        this.snapshot = new TransactionTemplate(transactions);
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.clock = generatedAtClock;
    }

    /** {@inheritDoc} */
    @Override
    public CourseMovementsPage myMovements(String courseCohortId, CourseMovementsQuery query) {
        Objects.requireNonNull(query, "query");
        String studentId = requireCaller(courseCohortId);
        CourseMovementsQuery own = query.forStudent(studentId);
        CourseMovementsPage page = snapshot.execute(transaction -> {
            requireAccount(courseCohortId, studentId);
            long total = movements.count(courseCohortId, own);
            return new CourseMovementsPage(movements.findPage(courseCohortId, own).stream()
                    .map(StudentEconomyServiceImpl::forStudent).toList(), own.page(), own.size(), total,
                    (int) ((total + own.size() - 1) / own.size()));
        });
        return Objects.requireNonNull(page, "movements");
    }

    /** {@inheritDoc} */
    @Override
    public StudentEconomySummaryResponse mySummary(String courseCohortId, EconomyWindow window) {
        Objects.requireNonNull(window, "window");
        String studentId = requireCaller(courseCohortId);
        StudentEconomySummaryResponse summary = snapshot.execute(transaction -> {
            StudentEconomyAccount account = requireAccount(courseCohortId, studentId);
            CohortLedgerTotals ledgers = economy.sumAccountLedgers(account.accountId(), window.from(), window.to());
            return new StudentEconomySummaryResponse(courseCohortId, studentId, clock.instant(), window.from(),
                    window.to(), account.active(), account.totalBalance(), account.reservedBalance(),
                    account.totalBalance().subtract(account.reservedBalance()), ledgers.coinsEarned(),
                    ledgers.coinsSpent(), ledgers.livesLost(), account.currentLives());
        });
        return Objects.requireNonNull(summary, "summary");
    }

    // The caller is the student; the list also shows lives and items, so it needs those permissions.
    private String requireCaller(String courseCohortId) {
        if (courseCohortId == null || courseCohortId.isBlank()) {
            throw BlankIdentifierException.forCohort();
        }
        AuthenticatedActor actor = identityProvider.currentActor();
        try {
            AuthzIdentity identity = AuthzIdentity.current(authzProperties.getHeaders());
            permissionEvaluator.require(identity, AccountingPermissions.LIVES_SELF_READ, LEGACY_STUDENT_ROLES);
            permissionEvaluator.require(identity, AccountingPermissions.INVENTORY_SELF_READ, LEGACY_STUDENT_ROLES);
        } catch (PermissionDeniedException denied) {
            throw new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN, denied);
        }
        return actor.subjectId();
    }

    // Like GET /me: enrollment may not have created the account yet.
    private StudentEconomyAccount requireAccount(String courseCohortId, String studentId) {
        return economy.findStudentAccount(courseCohortId, studentId)
                .orElseThrow(AccountNotYetProvisionedException::new);
    }

    /**
     * The row as the own histories show it: without who performed it, and without the free reason
     * of a reversal, which may carry personal data (B9, coins-reference.md, 2.2).
     * @param entry one row of the cohort movements
     * @return the row for the student
     */
    private static CourseMovementEntry forStudent(CourseMovementEntry entry) {
        return new CourseMovementEntry(entry.resource(), entry.studentId(), withoutReason(entry.coins()),
                withoutReason(entry.lives()), entry.item(), null, null, entry.transactionRef());
    }

    private static LedgerEntryView withoutReason(LedgerEntryView entry) {
        if (entry == null || entry.movementType() != CoinMovementType.COINS_REVERSAL || entry.description() == null) {
            return entry;
        }
        return new LedgerEntryView(entry.id(), entry.amount(), entry.balanceAfter(), entry.movementType(),
                entry.sourceReferenceId(), null, entry.createdDatetime(), entry.reversionOfId(),
                entry.reversedByEntryId());
    }

    private static LivesLedgerEntryView withoutReason(LivesLedgerEntryView entry) {
        if (entry == null || entry.movementType() != LifeMovementType.LIFE_REVERSAL || entry.description() == null) {
            return entry;
        }
        return new LivesLedgerEntryView(entry.id(), entry.quantity(), entry.livesAfter(), entry.movementType(),
                entry.sourceReferenceId(), null, entry.createdDatetime(), entry.reversionOfId(),
                entry.reversedByEntryId());
    }
}
