package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseEconomyTimelineResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementEntry;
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
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.MovementResource;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.PlatformEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.StudentEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.BlankIdentifierException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentEconomyAccount;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortAccountTotals;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortLedgerTotals;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CourseEconomyRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CourseMovementsRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.PlatformAccountTotals;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.CourseEconomyAudit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CourseEconomyServiceImplTest {
    private static final String ORGANIZATION = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final String COHORT = "cohort-1";
    private static final Instant NOW = Instant.parse("2026-10-23T12:00:00Z");
    private static final Instant FROM = Instant.parse("2026-10-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-11-01T00:00:00Z");
    private static final AuthenticatedActor PROFESSOR = new AuthenticatedActor("prof-1", Set.of("PROFESSOR"));
    private static final AuthenticatedActor ADMIN = new AuthenticatedActor("admin-1", Set.of("ADMIN"));

    @Mock
    private CourseEconomyRepository repository;
    @Mock
    private CourseMovementsRepository movements;
    @Mock
    private AccountIdentityProvider identityProvider;
    @Mock
    private AccountAuthorizationService authorization;
    @Mock
    private CourseEconomyAudit audit;
    @Mock
    private PlatformTransactionManager transactions;
    private CourseEconomyServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new CourseEconomyServiceImpl(repository, movements, transactions, identityProvider, authorization,
                audit, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void theSummaryAveragesOnlyTheActiveAccountsAndKeepsReservedApartFromSpent() {
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        when(repository.sumAccounts(COHORT)).thenReturn(new CohortAccountTotals(40, 38,
                new BigDecimal("4700.00"), new BigDecimal("250.00"), new BigDecimal("4446.00"), 3, 91));
        when(repository.sumLedgers(COHORT, FROM, TO)).thenReturn(
                new CohortLedgerTotals(null, new BigDecimal("12000.00"), new BigDecimal("7300.00"), 64));
        EconomyItemsSummary items = new EconomyItemsSummary(30, 12, 2, 9, 1);
        when(repository.countItems(COHORT)).thenReturn(items);

        CourseEconomySummaryResponse summary = service.summary(COHORT, new EconomyWindow(FROM, TO));

        assertEquals(new CourseEconomySummaryResponse(COHORT, NOW, FROM, TO, EconomyStatus.AVAILABLE,
                new EconomyAccountsSummary(40, 38),
                new EconomyCoinsSummary(new BigDecimal("12000.00"), new BigDecimal("7300.00"),
                        new BigDecimal("4700.00"), new BigDecimal("250.00"), new BigDecimal("117.00")),
                new EconomyLivesSummary(64, 3, new BigDecimal("2.39")), items), summary);
        InOrder order = inOrder(authorization, transactions, repository, audit);
        order.verify(authorization).authorizeCohortStaff(PROFESSOR, COHORT);
        // Courses answers before the snapshot opens, and both reads share it.
        order.verify(transactions).getTransaction(argThat(CourseEconomyServiceImplTest::readOnlySnapshot));
        order.verify(repository).sumAccounts(COHORT);
        order.verify(repository).sumLedgers(COHORT, FROM, TO);
        order.verify(repository).countItems(COHORT);
        order.verify(transactions).commit(any());
        order.verify(audit).succeeded(PROFESSOR, COHORT, "SUMMARY");
    }

    @Test
    void theStudentSummaryAddsTheLedgersOfThatAccountOnlyAndTellsTheBalancesNow() {
        UUID account = UUID.randomUUID();
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        when(repository.findStudentAccount(COHORT, "student-1")).thenReturn(Optional.of(new StudentEconomyAccount(
                account, true, new BigDecimal("120.00"), new BigDecimal("20.00"), 2)));
        when(repository.sumAccountLedgers(account, FROM, TO)).thenReturn(
                new CohortLedgerTotals(null, new BigDecimal("150.00"), new BigDecimal("30.00"), 1));

        StudentEconomySummaryResponse summary = service.studentSummary(COHORT, "student-1",
                new EconomyWindow(FROM, TO));

        assertEquals(new StudentEconomySummaryResponse(COHORT, "student-1", NOW, FROM, TO, true,
                new BigDecimal("120.00"), new BigDecimal("20.00"), new BigDecimal("100.00"),
                new BigDecimal("150.00"), new BigDecimal("30.00"), 1, 2), summary);
        InOrder order = inOrder(authorization, transactions, repository, audit);
        order.verify(authorization).authorizeCohortStaff(PROFESSOR, COHORT);
        order.verify(transactions).getTransaction(argThat(CourseEconomyServiceImplTest::readOnlySnapshot));
        order.verify(repository).findStudentAccount(COHORT, "student-1");
        order.verify(repository).sumAccountLedgers(account, FROM, TO);
        order.verify(audit).succeeded(PROFESSOR, COHORT, "STUDENT_SUMMARY");
    }

    @Test
    void aStudentWithoutAnAccountInTheCohortIsNotFoundAndAudited() {
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        when(repository.findStudentAccount(COHORT, "ghost")).thenReturn(Optional.empty());

        assertThrows(AccountNotFoundException.class,
                () -> service.studentSummary(COHORT, "ghost", new EconomyWindow(null, null)));

        verify(audit).rejected(PROFESSOR, COHORT, "STUDENT_SUMMARY", "ACCOUNT_NOT_FOUND");
    }

    @Test
    void aStudentSummaryWithoutStudentIsABadRequestBeforeAnythingIsRead() {
        assertThrows(BlankIdentifierException.class,
                () -> service.studentSummary(COHORT, " ", new EconomyWindow(null, null)));

        verifyNoInteractions(authorization, repository, audit);
    }

    @Test
    void aDeniedStudentSummaryReadsNothing() {
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        doThrow(new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN))
                .when(authorization).authorizeCohortStaff(PROFESSOR, COHORT);

        assertThrows(AccountAccessDeniedException.class,
                () -> service.studentSummary(COHORT, "student-1", new EconomyWindow(null, null)));

        verifyNoInteractions(repository);
    }

    @Test
    void aCohortWithoutAccountsIsNoDataWithNullAverages() {
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        when(repository.sumAccounts(COHORT)).thenReturn(
                new CohortAccountTotals(0, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0, 0));
        when(repository.sumLedgers(COHORT, null, null)).thenReturn(
                new CohortLedgerTotals(null, BigDecimal.ZERO, BigDecimal.ZERO, 0));

        CourseEconomySummaryResponse summary = service.summary(COHORT, new EconomyWindow(null, null));

        assertEquals(EconomyStatus.NO_DATA, summary.status());
        assertNull(summary.coins().averagePerStudent());
        assertNull(summary.lives().averagePerStudent());
    }

    @Test
    void onlyInactiveAccountsHaveDataButNoAverage() {
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        when(repository.sumAccounts(COHORT)).thenReturn(new CohortAccountTotals(2, 0,
                new BigDecimal("80.00"), BigDecimal.ZERO, BigDecimal.ZERO, 0, 0));
        when(repository.sumLedgers(COHORT, null, null)).thenReturn(
                new CohortLedgerTotals(null, new BigDecimal("80.00"), BigDecimal.ZERO, 1));

        CourseEconomySummaryResponse summary = service.summary(COHORT, new EconomyWindow(null, null));

        assertEquals(EconomyStatus.AVAILABLE, summary.status());
        assertEquals(new BigDecimal("80.00"), summary.coins().inCirculation());
        assertNull(summary.coins().averagePerStudent());
        assertNull(summary.lives().averagePerStudent());
    }

    @Test
    void aDeniedQueryReadsNothingAndLeavesARejectedLine() {
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        AccountAccessDeniedException denied =
                new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN);
        doThrow(denied).when(authorization).authorizeCohortStaff(PROFESSOR, COHORT);

        assertThrows(AccountAccessDeniedException.class,
                () -> service.summary(COHORT, new EconomyWindow(null, null)));

        verifyNoInteractions(repository, transactions);
        verify(audit).rejected(PROFESSOR, COHORT, "SUMMARY", AccountAccessDeniedException.Reason.FORBIDDEN);
    }

    @Test
    void theMovementsReadThePageAndItsTotalInOneSnapshotAfterCourses() {
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        CourseMovementsQuery query = CourseMovementsQuery.of(1, 20, null, null, null, null, null);
        CourseMovementEntry entry = new CourseMovementEntry(MovementResource.COINS, "student-1", null, null, null,
                null, null, null);
        when(movements.count(COHORT, query)).thenReturn(41L);
        when(movements.findPage(COHORT, query)).thenReturn(List.of(entry));

        CourseMovementsPage page = service.movements(COHORT, query);

        assertEquals(new CourseMovementsPage(List.of(entry), 1, 20, 41, 3), page);
        InOrder order = inOrder(authorization, transactions, movements, audit);
        order.verify(authorization).authorizeCohortStaff(PROFESSOR, COHORT);
        order.verify(transactions).getTransaction(argThat(CourseEconomyServiceImplTest::readOnlySnapshot));
        order.verify(movements).count(COHORT, query);
        order.verify(movements).findPage(COHORT, query);
        order.verify(transactions).commit(any());
        order.verify(audit).succeeded(PROFESSOR, COHORT, "MOVEMENTS");
    }

    @Test
    void deniedMovementsReadNothingAndLeaveARejectedLine() {
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        doThrow(new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN))
                .when(authorization).authorizeCohortStaff(PROFESSOR, COHORT);
        CourseMovementsQuery query = CourseMovementsQuery.of(0, 20, null, null, null, null, null);

        assertThrows(AccountAccessDeniedException.class, () -> service.movements(COHORT, query));

        verifyNoInteractions(movements, transactions);
        verify(audit).rejected(PROFESSOR, COHORT, "MOVEMENTS", AccountAccessDeniedException.Reason.FORBIDDEN);
    }

    @Test
    void theTimelineFoldsDaysIntoIsoWeeksAndFillsTheEmptyOnes() {
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        when(repository.sumLedgersPerDay(COHORT, null, null)).thenReturn(List.of(
                day(LocalDate.of(2026, 10, 5), "100.00", "0", 0),
                day(LocalDate.of(2026, 10, 11), "50.00", "30.00", 2),
                day(LocalDate.of(2026, 10, 21), "-20.00", "10.00", 1)));

        CourseEconomyTimelineResponse timeline =
                service.timeline(COHORT, EconomyGranularity.WEEK, new EconomyWindow(null, null));

        assertEquals(EconomyStatus.AVAILABLE, timeline.status());
        assertEquals(NOW, timeline.generatedAt());
        assertEquals(List.of(
                new EconomyTimelinePoint("2026-W41", new BigDecimal("150.00"), new BigDecimal("30.00"), 2),
                new EconomyTimelinePoint("2026-W42", BigDecimal.ZERO, BigDecimal.ZERO, 0),
                new EconomyTimelinePoint("2026-W43", new BigDecimal("-20.00"), new BigDecimal("10.00"), 1)),
                timeline.points());
        verify(audit).succeeded(PROFESSOR, COHORT, "TIMELINE");
        verify(transactions).getTransaction(argThat(CourseEconomyServiceImplTest::readOnlySnapshot));
    }

    @Test
    void theTimelineByMonthAndByDayUsesTheirOwnLabels() {
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        when(repository.sumLedgersPerDay(COHORT, null, null)).thenReturn(List.of(
                day(LocalDate.of(2026, 9, 30), "10.00", "0", 0),
                day(LocalDate.of(2026, 10, 1), "5.00", "0", 1)));

        assertEquals(List.of("2026-09", "2026-10"),
                service.timeline(COHORT, EconomyGranularity.MONTH, new EconomyWindow(null, null))
                        .points().stream().map(EconomyTimelinePoint::period).toList());
        assertEquals(List.of("2026-09-30", "2026-10-01"),
                service.timeline(COHORT, EconomyGranularity.DAY, new EconomyWindow(null, null))
                        .points().stream().map(EconomyTimelinePoint::period).toList());
    }

    @Test
    void aTimelineWithoutMovementsIsNoData() {
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        when(repository.sumLedgersPerDay(COHORT, FROM, TO)).thenReturn(List.of());

        CourseEconomyTimelineResponse timeline =
                service.timeline(COHORT, EconomyGranularity.WEEK, new EconomyWindow(FROM, TO));

        assertEquals(EconomyStatus.NO_DATA, timeline.status());
        assertEquals(List.of(), timeline.points());
    }

    @Test
    void thePlatformSummaryAddsEveryCohortAndCountsTheCohorts() {
        when(identityProvider.currentActor()).thenReturn(ADMIN);
        when(repository.sumAllAccounts()).thenReturn(new PlatformAccountTotals(12, new CohortAccountTotals(400, 380,
                new BigDecimal("47000.00"), new BigDecimal("2500.00"), new BigDecimal("44460.00"), 30, 910)));
        when(repository.sumAllLedgers(FROM, TO)).thenReturn(
                new CohortLedgerTotals(null, new BigDecimal("120000.00"), new BigDecimal("73000.00"), 640));

        PlatformEconomySummaryResponse summary;
        try (OrganizationContext.Scope scope = OrganizationContext.open(ORGANIZATION)) {
            summary = service.platformSummary(new EconomyWindow(FROM, TO));
        }

        assertEquals(new PlatformEconomySummaryResponse(NOW, FROM, TO, EconomyStatus.AVAILABLE,
                new EconomyCohortsSummary(12), new EconomyAccountsSummary(400, 380),
                new EconomyCoinsSummary(new BigDecimal("120000.00"), new BigDecimal("73000.00"),
                        new BigDecimal("47000.00"), new BigDecimal("2500.00"), new BigDecimal("117.00")),
                new EconomyLivesSummary(640, 30, new BigDecimal("2.39"))), summary);
        InOrder order = inOrder(authorization, transactions, repository, audit);
        order.verify(authorization).authorizePlatformAdmin(ADMIN);
        order.verify(transactions).getTransaction(argThat(CourseEconomyServiceImplTest::readOnlySnapshot));
        order.verify(repository).sumAllAccounts();
        order.verify(repository).sumAllLedgers(FROM, TO);
        order.verify(transactions).commit(any());
        order.verify(audit).platformSucceeded(ADMIN);
    }

    @Test
    void aPlatformWithoutAccountsIsNoDataWithNullAverages() {
        when(identityProvider.currentActor()).thenReturn(ADMIN);
        when(repository.sumAllAccounts()).thenReturn(new PlatformAccountTotals(0,
                new CohortAccountTotals(0, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0, 0)));
        when(repository.sumAllLedgers(null, null)).thenReturn(
                new CohortLedgerTotals(null, BigDecimal.ZERO, BigDecimal.ZERO, 0));

        PlatformEconomySummaryResponse summary;
        try (OrganizationContext.Scope scope = OrganizationContext.open(ORGANIZATION)) {
            summary = service.platformSummary(new EconomyWindow(null, null));
        }

        assertEquals(EconomyStatus.NO_DATA, summary.status());
        assertEquals(new EconomyCohortsSummary(0), summary.cohorts());
        assertNull(summary.coins().averagePerStudent());
        assertNull(summary.lives().averagePerStudent());
    }

    @Test
    void aDeniedPlatformQueryReadsNothingAndLeavesARejectedLine() {
        when(identityProvider.currentActor()).thenReturn(PROFESSOR);
        doThrow(new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN))
                .when(authorization).authorizePlatformAdmin(PROFESSOR);

        assertThrows(AccountAccessDeniedException.class,
                () -> service.platformSummary(new EconomyWindow(null, null)));

        verifyNoInteractions(repository, transactions);
        verify(audit).platformRejected(PROFESSOR, AccountAccessDeniedException.Reason.FORBIDDEN);
    }

    @Test
    void anAdministratorWithoutAnOrganizationReadsNothing() {
        when(identityProvider.currentActor()).thenReturn(ADMIN);

        assertThrows(AccountAccessDeniedException.class,
                () -> service.platformSummary(new EconomyWindow(null, null)));

        verifyNoInteractions(repository, transactions);
        verify(audit).platformRejected(ADMIN, AccountAccessDeniedException.Reason.FORBIDDEN);
    }

    private static CohortLedgerTotals day(LocalDate day, String earned, String spent, long lost) {
        return new CohortLedgerTotals(day, new BigDecimal(earned), new BigDecimal(spent), lost);
    }

    private static boolean readOnlySnapshot(TransactionDefinition definition) {
        return definition.isReadOnly()
                && definition.getIsolationLevel() == TransactionDefinition.ISOLATION_REPEATABLE_READ;
    }
}
