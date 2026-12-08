package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseEconomyTimelineResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyAccountsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyCohortsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyCoinsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyGranularity;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyItemsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyLivesSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyStatus;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyTimelinePoint;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyWindow;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.PlatformEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.StudentEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.BlankIdentifierException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortAccountTotals;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortLedgerTotals;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CourseEconomyRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CourseMovementsRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.PlatformAccountTotals;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentEconomyAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.CourseEconomyAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.CourseEconomyService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Economy dashboard and movements of a cohort, behind the same flag as the other account queries. */
@Service
@ConditionalOnProperty(prefix = "app.accounts", name = "queries-enabled", havingValue = "true")
// Without a transaction while Courses answers the authorization, so no connection is held. The
// aggregate reads then run in one read-only REPEATABLE READ transaction: they all see the same
// snapshot, so earned - spent and in_circulation never mix two moments. Nothing is locked.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class CourseEconomyServiceImpl implements CourseEconomyService {
    private static final String VIEW_SUMMARY = "SUMMARY";
    private static final String VIEW_TIMELINE = "TIMELINE";
    private static final String VIEW_MOVEMENTS = "MOVEMENTS";
    private static final String VIEW_STUDENT_SUMMARY = "STUDENT_SUMMARY";
    /** Name of the window argument in a null check. */
    private static final String WINDOW = "window";
    /** Audit reason of a student without an account in the cohort. */
    private static final String ACCOUNT_NOT_FOUND = "ACCOUNT_NOT_FOUND";
    private static final int AVERAGE_SCALE = 2;

    /** Cohort-wide aggregate reads, never a student row. */
    private final CourseEconomyRepository repository;
    /** Movements of the cohort, one row per entry with its student. */
    private final CourseMovementsRepository movementsRepository;
    /** One snapshot for every aggregate read of a response. */
    private final TransactionTemplate snapshot;
    /** Actual verified identity adapter; no production fallback. */
    private final AccountIdentityProvider identityProvider;
    /** Staff policy of the cohort, confirmed against Courses. */
    private final AccountAuthorizationService authorization;
    /** Audit line of the staff query. */
    private final CourseEconomyAudit audit;
    /** Clock of generated_at. */
    private final Clock clock;

    /**
     * Production constructor, with the UTC clock.
     * @param economyRepository cohort-wide aggregate reads
     * @param cohortMovements movements of the cohort
     * @param transactions transaction manager of the snapshot
     * @param identity verified identity adapter
     * @param staffPolicy staff policy of the cohort
     * @param economyAudit audit line of the query
     */
    @Autowired
    public CourseEconomyServiceImpl(CourseEconomyRepository economyRepository,
                                    CourseMovementsRepository cohortMovements,
                                    PlatformTransactionManager transactions, AccountIdentityProvider identity,
                                    AccountAuthorizationService staffPolicy, CourseEconomyAudit economyAudit) {
        this(economyRepository, cohortMovements, transactions, identity, staffPolicy, economyAudit,
                Clock.systemUTC());
    }

    /** Test constructor, with a fixed clock. */
    CourseEconomyServiceImpl(CourseEconomyRepository economyRepository, CourseMovementsRepository cohortMovements,
                             PlatformTransactionManager transactions, AccountIdentityProvider identity,
                             AccountAuthorizationService staffPolicy, CourseEconomyAudit economyAudit,
                             Clock generatedAtClock) {
        this.repository = economyRepository;
        this.movementsRepository = cohortMovements;
        this.snapshot = new TransactionTemplate(transactions);
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.identityProvider = identity;
        this.authorization = staffPolicy;
        this.audit = economyAudit;
        this.clock = generatedAtClock;
    }

    /** {@inheritDoc} */
    @Override
    public CourseEconomySummaryResponse summary(String courseCohortId, EconomyWindow window) {
        Objects.requireNonNull(window, WINDOW);
        AuthenticatedActor actor = authorize(courseCohortId, VIEW_SUMMARY);
        SummarySnapshot read = snapshot.execute(transaction -> new SummarySnapshot(
                repository.sumAccounts(courseCohortId),
                repository.sumLedgers(courseCohortId, window.from(), window.to()),
                repository.countItems(courseCohortId)));
        CohortAccountTotals accounts = Objects.requireNonNull(read, "snapshot").accounts();
        CohortLedgerTotals ledgers = read.ledgers();
        CourseEconomySummaryResponse response = new CourseEconomySummaryResponse(courseCohortId, clock.instant(),
                window.from(), window.to(), status(accounts), accountsSummary(accounts),
                coinsSummary(accounts, ledgers), livesSummary(accounts, ledgers), read.items());
        audit.succeeded(actor, courseCohortId, VIEW_SUMMARY);
        return response;
    }

    /** {@inheritDoc} */
    @Override
    public StudentEconomySummaryResponse studentSummary(String courseCohortId, String studentId,
                                                        EconomyWindow window) {
        Objects.requireNonNull(window, WINDOW);
        if (studentId == null || studentId.isBlank()) {
            throw BlankIdentifierException.forAccount(studentId, courseCohortId);
        }
        AuthenticatedActor actor = authorize(courseCohortId, VIEW_STUDENT_SUMMARY);
        // The account and its sums in the same snapshot, so the totals are those of the balance read.
        StudentSnapshot read = snapshot.execute(transaction -> repository
                .findStudentAccount(courseCohortId, studentId)
                .map(account -> new StudentSnapshot(account,
                        repository.sumAccountLedgers(account.accountId(), window.from(), window.to())))
                .orElse(null));
        if (read == null) {
            audit.rejected(actor, courseCohortId, VIEW_STUDENT_SUMMARY, ACCOUNT_NOT_FOUND);
            throw new AccountNotFoundException(studentId, courseCohortId);
        }
        StudentEconomyAccount account = read.account();
        CohortLedgerTotals ledgers = read.ledgers();
        StudentEconomySummaryResponse response = new StudentEconomySummaryResponse(courseCohortId, studentId,
                clock.instant(), window.from(), window.to(), account.active(), account.totalBalance(),
                account.reservedBalance(), account.totalBalance().subtract(account.reservedBalance()),
                ledgers.coinsEarned(), ledgers.coinsSpent(), ledgers.livesLost(), account.currentLives());
        audit.succeeded(actor, courseCohortId, VIEW_STUDENT_SUMMARY);
        return response;
    }

    /** {@inheritDoc} */
    @Override
    public CourseMovementsPage movements(String courseCohortId, CourseMovementsQuery query) {
        Objects.requireNonNull(query, "query");
        AuthenticatedActor actor = authorize(courseCohortId, VIEW_MOVEMENTS);
        // The page and its total in the same snapshot, so total_elements is that of the page.
        CourseMovementsPage page = snapshot.execute(transaction -> {
            long total = movementsRepository.count(courseCohortId, query);
            return new CourseMovementsPage(movementsRepository.findPage(courseCohortId, query), query.page(),
                    query.size(), total, (int) ((total + query.size() - 1) / query.size()));
        });
        audit.succeeded(actor, courseCohortId, VIEW_MOVEMENTS);
        return Objects.requireNonNull(page, "movements");
    }

    /** {@inheritDoc} */
    @Override
    public PlatformEconomySummaryResponse platformSummary(EconomyWindow window) {
        Objects.requireNonNull(window, WINDOW);
        AuthenticatedActor actor = authorizePlatform();
        PlatformSnapshot read = snapshot.execute(transaction -> new PlatformSnapshot(
                repository.sumAllAccounts(), repository.sumAllLedgers(window.from(), window.to())));
        PlatformAccountTotals platform = Objects.requireNonNull(read, "snapshot").accounts();
        CohortAccountTotals accounts = platform.accounts();
        CohortLedgerTotals ledgers = read.ledgers();
        PlatformEconomySummaryResponse response = new PlatformEconomySummaryResponse(clock.instant(),
                window.from(), window.to(), status(accounts),
                new EconomyCohortsSummary(platform.cohortsWithAccounts()), accountsSummary(accounts),
                coinsSummary(accounts, ledgers), livesSummary(accounts, ledgers));
        audit.platformSucceeded(actor);
        return response;
    }

    private static EconomyStatus status(CohortAccountTotals accounts) {
        return accounts.total() == 0 ? EconomyStatus.NO_DATA : EconomyStatus.AVAILABLE;
    }

    private static EconomyAccountsSummary accountsSummary(CohortAccountTotals accounts) {
        return new EconomyAccountsSummary(accounts.total(), accounts.active());
    }

    private static EconomyCoinsSummary coinsSummary(CohortAccountTotals accounts, CohortLedgerTotals ledgers) {
        return new EconomyCoinsSummary(ledgers.coinsEarned(), ledgers.coinsSpent(), accounts.totalBalance(),
                accounts.reservedBalance(), average(accounts.activeTotalBalance(), accounts.active()));
    }

    private static EconomyLivesSummary livesSummary(CohortAccountTotals accounts, CohortLedgerTotals ledgers) {
        return new EconomyLivesSummary(ledgers.livesLost(), accounts.activeWithoutLives(),
                average(BigDecimal.valueOf(accounts.activeCurrentLives()), accounts.active()));
    }

    /** {@inheritDoc} */
    @Override
    public CourseEconomyTimelineResponse timeline(String courseCohortId, EconomyGranularity granularity,
                                                  EconomyWindow window) {
        Objects.requireNonNull(granularity, "granularity");
        Objects.requireNonNull(window, WINDOW);
        AuthenticatedActor actor = authorize(courseCohortId, VIEW_TIMELINE);
        List<CohortLedgerTotals> days = snapshot.execute(transaction ->
                repository.sumLedgersPerDay(courseCohortId, window.from(), window.to()));
        List<EconomyTimelinePoint> points = periods(Objects.requireNonNull(days, "snapshot"), granularity);
        EconomyStatus status = points.isEmpty() ? EconomyStatus.NO_DATA : EconomyStatus.AVAILABLE;
        CourseEconomyTimelineResponse response = new CourseEconomyTimelineResponse(courseCohortId, clock.instant(),
                granularity, window.from(), window.to(), status, points);
        audit.succeeded(actor, courseCohortId, VIEW_TIMELINE);
        return response;
    }

    private AuthenticatedActor authorize(String courseCohortId, String view) {
        AuthenticatedActor actor = identityProvider.currentActor();
        try {
            authorization.authorizeCohortStaff(actor, courseCohortId);
        } catch (AccountAccessDeniedException exception) {
            if (actor != null) {
                audit.rejected(actor, courseCohortId, view, exception.getReason());
            }
            throw exception;
        }
        return actor;
    }

    private AuthenticatedActor authorizePlatform() {
        AuthenticatedActor actor = identityProvider.currentActor();
        try {
            authorization.authorizePlatformAdmin(actor);
            // The totals are those of the caller organization; without one there is nothing to add up.
            if (OrganizationContext.current().isEmpty()) {
                throw new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN);
            }
        } catch (AccountAccessDeniedException exception) {
            if (actor != null) {
                audit.platformRejected(actor, exception.getReason());
            }
            throw exception;
        }
        return actor;
    }

    // Folds the days into periods, oldest first, and fills the periods between the first and
    // the last one with zeros: a period without movements is a real zero, not a missing value.
    private static List<EconomyTimelinePoint> periods(List<CohortLedgerTotals> days, EconomyGranularity granularity) {
        Map<LocalDate, CohortLedgerTotals> byPeriod = new LinkedHashMap<>();
        for (CohortLedgerTotals day : days) {
            byPeriod.merge(granularity.start(day.day()), day, CourseEconomyServiceImpl::add);
        }
        if (byPeriod.isEmpty()) {
            return List.of();
        }
        LocalDate first = byPeriod.keySet().stream().min(LocalDate::compareTo).orElseThrow();
        LocalDate last = byPeriod.keySet().stream().max(LocalDate::compareTo).orElseThrow();
        List<EconomyTimelinePoint> points = new ArrayList<>();
        for (LocalDate start = first; !start.isAfter(last); start = granularity.next(start)) {
            CohortLedgerTotals sums = byPeriod.get(start);
            points.add(sums == null
                    ? new EconomyTimelinePoint(granularity.label(start), BigDecimal.ZERO, BigDecimal.ZERO, 0)
                    : new EconomyTimelinePoint(granularity.label(start), sums.coinsEarned(), sums.coinsSpent(),
                    sums.livesLost()));
        }
        return points;
    }

    private static CohortLedgerTotals add(CohortLedgerTotals left, CohortLedgerTotals right) {
        return new CohortLedgerTotals(left.day(), left.coinsEarned().add(right.coinsEarned()),
                left.coinsSpent().add(right.coinsSpent()), left.livesLost() + right.livesLost());
    }

    // Without active accounts there is no average: null, never zero.
    private static BigDecimal average(BigDecimal sum, long active) {
        if (active == 0) {
            return null;
        }
        return sum.divide(BigDecimal.valueOf(active), AVERAGE_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * The aggregate reads of a summary, taken in the same snapshot.
     * @param accounts stored counters of the cohort
     * @param ledgers ledger sums of the window
     * @param items item instances of the active accounts by state
     */
    private record SummarySnapshot(CohortAccountTotals accounts, CohortLedgerTotals ledgers,
                                   EconomyItemsSummary items) {
    }

    /**
     * The account of one student and its ledger sums, read in one snapshot.
     * @param account the account values
     * @param ledgers ledger sums of the window over that account
     */
    private record StudentSnapshot(StudentEconomyAccount account, CohortLedgerTotals ledgers) {
    }

    /**
     * The two aggregate reads of the platform summary, taken in the same snapshot.
     * @param accounts stored counters of every cohort
     * @param ledgers ledger sums of the window over every cohort
     */
    private record PlatformSnapshot(PlatformAccountTotals accounts, CohortLedgerTotals ledgers) {
    }
}
