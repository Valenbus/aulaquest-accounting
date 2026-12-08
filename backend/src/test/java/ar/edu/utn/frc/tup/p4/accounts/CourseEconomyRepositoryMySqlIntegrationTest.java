package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortAccountTotals;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortLedgerTotals;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CourseEconomyRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.PlatformAccountTotals;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentEconomyAccount;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * tpi-accounting#373: the economy aggregates of a cohort, against real MySQL and the real
 * schema. Earned minus spent, with no window, has to be the sum of totalBalance (the same
 * base as the coins reconciliation), reversals count on the side they reverse, and another
 * cohort, or another organization, never leaks in.
 *
 * <p>The MySQL container is shared: the test deletes every row it created.</p>
 */
class CourseEconomyRepositoryMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    /** Organization of the fixture cohorts. */
    private static final String ORGANIZATION = TestOrganizations.TEST_ORGANIZATION_ID;
    /** Another organization, whose accounts must never be added in. */
    private static final String OTHER_ORGANIZATION = "22222222-2222-4222-8222-222222222222";
    /** Monday of ISO week 41. */
    private static final Instant DAY_1 = Instant.parse("2026-10-05T10:00:00Z");
    /** Wednesday of the same week. */
    private static final Instant DAY_2 = Instant.parse("2026-10-07T10:00:00Z");
    /** Wednesday of ISO week 42. */
    private static final Instant DAY_9 = Instant.parse("2026-10-14T10:00:00Z");

    @Autowired
    private CourseEconomyRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    private final List<UUID> accounts = new ArrayList<>();
    private String cohort;

    @BeforeEach
    void createCohort() {
        cohort = UUID.randomUUID().toString();
        // Active: +100, -30 bought, a rectified result worth +10 then -4, 10 reserved, 2 lives.
        UUID first = account(cohort, true, "76.00", "10.00", 2, 0);
        String credit = coins(first, "100.00", "CHALLENGE_CREDIT", null, DAY_1);
        coins(first, "-30.00", "DIRECT_PURCHASE_DEBIT", null, DAY_2);
        coins(first, "10.00", "CHALLENGE_ADJUSTMENT_CREDIT", null, DAY_9);
        coins(first, "-4.00", "CHALLENGE_ADJUSTMENT_DEBIT", null, DAY_9);
        // Active: +50, +20 reversed a week later, lost its last life.
        UUID second = account(cohort, true, "50.00", "0.00", 0, 1);
        coins(second, "50.00", "CHALLENGE_CREDIT", null, DAY_1);
        String reversedCredit = coins(second, "20.00", "CHALLENGE_CREDIT", null, DAY_2);
        coins(second, "-20.00", "COINS_REVERSAL", reversedCredit, DAY_9);
        lives(second, -1, "CHALLENGE_DEDUCT", null, DAY_2);
        // A rectified result a week later: a loss (it counts 1 even with a 0 entry) and its undo.
        lives(second, 0, "CHALLENGE_LOSS_ADJUSTMENT_DEBIT", null, DAY_9);
        lives(second, 1, "CHALLENGE_LOSS_ADJUSTMENT_CREDIT", null, DAY_9);
        lives(first, -1, "CHALLENGE_LOSS_ADJUSTMENT_DEBIT", null, DAY_9);
        // The adjustment of a recovery is never a loss.
        lives(first, 1, "CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT", null, DAY_9);
        // Inactive: its history still counts in the totals, never in the averages.
        UUID third = account(cohort, false, "40.00", "0.00", 3, 0);
        coins(third, "40.00", "CHALLENGE_CREDIT", null, DAY_1);
        String reversedDebit = coins(third, "-15.00", "AUCTION_WIN_DEBIT", null, DAY_2);
        coins(third, "15.00", "COINS_REVERSAL", reversedDebit, DAY_9);
        String loss = lives(third, -1, "CHALLENGE_DEDUCT", null, DAY_2);
        lives(third, 1, "LIFE_REVERSAL", loss, DAY_9);
        // Another cohort, same days.
        UUID noise = account(UUID.randomUUID().toString(), true, "999.00", "5.00", 0, 1);
        coins(noise, "999.00", "CHALLENGE_CREDIT", null, DAY_1);
        lives(noise, -1, "CHALLENGE_DEDUCT", null, DAY_1);
        assertEquals(36, credit.length());
    }

    /** Fixture-only DELETE: the application never deletes ledger entries or accounts. */
    @AfterEach
    void deleteCreatedData() {
        for (UUID id : accounts) {
            LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", id.toString());
            LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", id.toString());
            LedgerCleanup.delete(jdbc, "DELETE FROM lives_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", id.toString());
            LedgerCleanup.delete(jdbc, "DELETE FROM lives_ledgers WHERE account_id = ?", id.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", id.toString());
        }
        accounts.clear();
    }

    @Test
    void sumsTheStoredCountersOfTheCohortOnly() {
        CohortAccountTotals totals = repository.sumAccounts(cohort);

        assertEquals(3, totals.total());
        assertEquals(2, totals.active());
        assertEquals(new BigDecimal("166.00"), totals.totalBalance());
        assertEquals(new BigDecimal("10.00"), totals.reservedBalance());
        assertEquals(new BigDecimal("126.00"), totals.activeTotalBalance());
        assertEquals(1, totals.activeWithoutLives());
        assertEquals(2, totals.activeCurrentLives());
    }

    @Test
    void theSumsOfEachAccountOfTheCohortAddUpToTheSumsOfTheCohort() {
        CohortLedgerTotals perAccount = new CohortLedgerTotals(null, BigDecimal.ZERO, BigDecimal.ZERO, 0);
        for (UUID account : accounts.subList(0, 3)) {
            perAccount = add(perAccount, repository.sumAccountLedgers(account, null, null));
        }

        assertEquals(plain(repository.sumLedgers(cohort, null, null)), plain(perAccount));
        assertEquals(plain(new CohortLedgerTotals(null, new BigDecimal("50"), BigDecimal.ZERO, 1)),
                plain(repository.sumAccountLedgers(accounts.get(1), null, null)),
                "the reversed credit lowers what was earned, the undone loss is not counted");
        assertEquals(0, new BigDecimal("6").compareTo(repository.sumAccountLedgers(accounts.get(0), DAY_9, null)
                .coinsEarned()), "the window applies to one account too");
    }

    @Test
    void theStudentAccountIsFoundByStudentAndCohortAndNeverInAnotherCohort() {
        UUID second = accounts.get(1);
        String student = jdbc.queryForObject("SELECT student_id FROM student_accounts WHERE id = ?", String.class,
                second.toString());

        StudentEconomyAccount found = repository.findStudentAccount(cohort, student).orElseThrow();

        assertEquals(second, found.accountId());
        assertTrue(found.active());
        assertEquals(0, new BigDecimal("50.00").compareTo(found.totalBalance()));
        assertEquals(0, found.currentLives());
        assertTrue(repository.findStudentAccount(UUID.randomUUID().toString(), student).isEmpty());
    }

    @Test
    void withoutAWindowEarnedMinusSpentIsTheSumOfTotalBalance() {
        CohortLedgerTotals ledgers = repository.sumLedgers(cohort, null, null);

        assertEquals(new BigDecimal("196.00"), ledgers.coinsEarned());
        assertEquals(new BigDecimal("30.00"), ledgers.coinsSpent());
        assertEquals(repository.sumAccounts(cohort).totalBalance(),
                ledgers.coinsEarned().subtract(ledgers.coinsSpent()));
        assertEquals(2, ledgers.livesLost());
    }

    @Test
    void aWindowCountsEachEntryOnItsOwnDate() {
        CohortLedgerTotals firstWeek = repository.sumLedgers(cohort, DAY_1, DAY_9);

        assertEquals(new BigDecimal("210.00"), firstWeek.coinsEarned());
        assertEquals(new BigDecimal("45.00"), firstWeek.coinsSpent());
        assertEquals(2, firstWeek.livesLost());

        CohortLedgerTotals secondWeek = repository.sumLedgers(cohort, DAY_9, null);

        assertEquals(new BigDecimal("-14.00"), secondWeek.coinsEarned());
        assertEquals(new BigDecimal("-15.00"), secondWeek.coinsSpent());
        assertEquals(0, secondWeek.livesLost());
    }

    @Test
    void groupsBothLedgersPerDayOldestFirst() {
        List<CohortLedgerTotals> days = repository.sumLedgersPerDay(cohort, null, null);

        assertEquals(List.of(
                new CohortLedgerTotals(LocalDate.of(2026, 10, 5), new BigDecimal("190.00"), BigDecimal.ZERO, 0),
                new CohortLedgerTotals(LocalDate.of(2026, 10, 7), new BigDecimal("20.00"), new BigDecimal("45.00"), 2),
                new CohortLedgerTotals(LocalDate.of(2026, 10, 14), new BigDecimal("-14.00"),
                        new BigDecimal("-15.00"), 0)),
                days.stream().map(CourseEconomyRepositoryMySqlIntegrationTest::normalized).toList());
    }

    // Coins are Instants and lives are LocalDateTimes of the JVM clock; both are written through the
    // UTC session, so a movement on each side of midnight UTC lands on the same day in both ledgers,
    // whatever the zone of the JVM that runs the test.
    @Test
    void bothLedgersCountTheDayInUtcAroundMidnight() {
        String border = UUID.randomUUID().toString();
        UUID id = account(border, true, "15.00", "0.00", 1, 2);
        Instant beforeMidnight = Instant.parse("2026-10-20T23:59:59Z");
        Instant afterMidnight = Instant.parse("2026-10-21T00:00:01Z");
        coins(id, "10.00", "CHALLENGE_CREDIT", null, beforeMidnight);
        lives(id, -1, "CHALLENGE_DEDUCT", null, beforeMidnight);
        coins(id, "5.00", "CHALLENGE_CREDIT", null, afterMidnight);
        lives(id, -1, "CHALLENGE_DEDUCT", null, afterMidnight);

        assertEquals(List.of(
                new CohortLedgerTotals(LocalDate.of(2026, 10, 20), new BigDecimal("10.00"), BigDecimal.ZERO, 1),
                new CohortLedgerTotals(LocalDate.of(2026, 10, 21), new BigDecimal("5.00"), BigDecimal.ZERO, 1)),
                repository.sumLedgersPerDay(border, null, null).stream()
                        .map(CourseEconomyRepositoryMySqlIntegrationTest::normalized).toList());
        assertEquals(1, repository.sumLedgers(border, afterMidnight.minusSeconds(1), null).livesLost());
    }

    @Test
    void aCohortWithoutAccountsIsAllZero() {
        String empty = UUID.randomUUID().toString();

        assertEquals(0, repository.sumAccounts(empty).total());
        assertEquals(BigDecimal.ZERO, repository.sumAccounts(empty).totalBalance());
        assertEquals(new CohortLedgerTotals(null, BigDecimal.ZERO, BigDecimal.ZERO, 0),
                repository.sumLedgers(empty, null, null));
        assertEquals(List.of(), repository.sumLedgersPerDay(empty, null, null));
    }

    // tpi-accounting#374: the organization total is the exact sum of the cohort summaries of that
    // organization. The container is shared, so the expected value is built from every cohort of the
    // organization in the database, not from fixed numbers.
    @Test
    void theOrganizationTotalsAreTheExactSumOfEveryCohortOfTheOrganization() {
        UUID foreign = account(OTHER_ORGANIZATION, UUID.randomUUID().toString(), true, "500.00", "0.00", 1, 0);
        coins(foreign, "500.00", "CHALLENGE_CREDIT", null, DAY_1);
        lives(foreign, -1, "CHALLENGE_DEDUCT", null, DAY_2);
        List<String> cohorts = jdbc.queryForList(
                "SELECT DISTINCT course_cohort_id FROM student_accounts WHERE organization_id = ?",
                String.class, ORGANIZATION);
        CohortAccountTotals accountsSum = new CohortAccountTotals(0, 0, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, 0, 0);
        CohortLedgerTotals ledgersSum = new CohortLedgerTotals(null, BigDecimal.ZERO, BigDecimal.ZERO, 0);
        CohortLedgerTotals windowSum = ledgersSum;
        for (String each : cohorts) {
            accountsSum = add(accountsSum, repository.sumAccounts(each));
            ledgersSum = add(ledgersSum, repository.sumLedgers(each, null, null));
            windowSum = add(windowSum, repository.sumLedgers(each, DAY_1, DAY_9));
        }

        PlatformAccountTotals platform;
        CohortLedgerTotals ledgers;
        CohortLedgerTotals window;
        try (OrganizationContext.Scope scope = OrganizationContext.open(ORGANIZATION)) {
            platform = repository.sumAllAccounts();
            ledgers = repository.sumAllLedgers(null, null);
            window = repository.sumAllLedgers(DAY_1, DAY_9);
        }

        assertEquals(cohorts.size(), platform.cohortsWithAccounts());
        assertEquals(plain(accountsSum), plain(platform.accounts()));
        assertEquals(plain(ledgersSum), plain(ledgers));
        assertEquals(plain(windowSum), plain(window));
        // The fixture cohort and the noise cohort are both in.
        assertTrue(platform.cohortsWithAccounts() >= 2);
    }

    private static CohortAccountTotals add(CohortAccountTotals left, CohortAccountTotals right) {
        return new CohortAccountTotals(left.total() + right.total(), left.active() + right.active(),
                left.totalBalance().add(right.totalBalance()), left.reservedBalance().add(right.reservedBalance()),
                left.activeTotalBalance().add(right.activeTotalBalance()),
                left.activeWithoutLives() + right.activeWithoutLives(),
                left.activeCurrentLives() + right.activeCurrentLives());
    }

    private static CohortLedgerTotals add(CohortLedgerTotals left, CohortLedgerTotals right) {
        return new CohortLedgerTotals(null, left.coinsEarned().add(right.coinsEarned()),
                left.coinsSpent().add(right.coinsSpent()), left.livesLost() + right.livesLost());
    }

    // Compares BigDecimal values regardless of their scale ("0" and "0.00" are the same amount).
    private static CohortAccountTotals plain(CohortAccountTotals totals) {
        return new CohortAccountTotals(totals.total(), totals.active(), plain(totals.totalBalance()),
                plain(totals.reservedBalance()), plain(totals.activeTotalBalance()), totals.activeWithoutLives(),
                totals.activeCurrentLives());
    }

    private static CohortLedgerTotals plain(CohortLedgerTotals totals) {
        return new CohortLedgerTotals(totals.day(), plain(totals.coinsEarned()), plain(totals.coinsSpent()),
                totals.livesLost());
    }

    private static BigDecimal plain(BigDecimal value) {
        return value.signum() == 0 ? BigDecimal.ZERO : value.stripTrailingZeros();
    }

    // MySQL answers 0 for a day without coins as "0", not "0.00": compare the value only.
    private static CohortLedgerTotals normalized(CohortLedgerTotals day) {
        return new CohortLedgerTotals(day.day(), scale(day.coinsEarned()), scale(day.coinsSpent()), day.livesLost());
    }

    private static BigDecimal scale(BigDecimal value) {
        return value.signum() == 0 ? BigDecimal.ZERO : value;
    }

    private UUID account(String cohortId, boolean active, String total, String reserved, int lives, int lost) {
        return account(ORGANIZATION, cohortId, active, total, reserved, lives, lost);
    }

    private UUID account(String organizationId, String cohortId, boolean active, String total, String reserved,
                         int lives, int lost) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id,"
                        + " total_balance, reserved_balance, current_lives, total_lives_lost, is_active, created_user,"
                        + " last_updated_user) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id.toString(), organizationId, UUID.randomUUID().toString(), cohortId, UUID.randomUUID().toString(),
                new BigDecimal(total), new BigDecimal(reserved), lives, lost, active, USER, USER);
        accounts.add(id);
        return id;
    }

    private String coins(UUID account, String amount, String type, String reversionOf, Instant at) {
        String id = UUID.randomUUID().toString();
        boolean reversal = reversionOf != null;
        jdbc.update("INSERT INTO coins_ledgers (id, account_id, amount, balance_after, movement_type,"
                        + " source_reference_id, reversion_of_id, performed_by_actor_id, performed_by_actor_role,"
                        + " created_datetime, created_user, last_updated_datetime, last_updated_user)"
                        + " VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, account.toString(), new BigDecimal(amount), type, UUID.randomUUID().toString(), reversionOf,
                reversal ? USER : null, reversal ? "ADMIN" : null, Timestamp.from(at), USER, Timestamp.from(at),
                USER);
        return id;
    }

    // LivesLedgerEntryEntity writes LocalDateTime.now() and Hibernate binds it as a Timestamp, which
    // the UTC session (MysqlConnectionConfig) stores in UTC: a Timestamp of the instant does the same.
    private String lives(UUID account, int quantity, String type, String reversionOf, Instant at) {
        String id = UUID.randomUUID().toString();
        boolean reversal = reversionOf != null;
        Timestamp local = Timestamp.valueOf(LocalDateTime.ofInstant(at, ZoneId.systemDefault()));
        jdbc.update("INSERT INTO lives_ledgers (id, account_id, quantity, lives_after, movement_type,"
                        + " source_reference_id, reversion_of_id, performed_by_actor_id, performed_by_actor_role,"
                        + " created_datetime, created_user, last_updated_datetime, last_updated_user)"
                        + " VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, account.toString(), quantity, type, UUID.randomUUID().toString(), reversionOf,
                reversal ? USER : null, reversal ? "ADMIN" : null, local, USER, local, USER);
        return id;
    }
}
