package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CoinsAmountFilter;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementEntry;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyItemsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.MovementResource;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CourseEconomyRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CourseMovementsRepository;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The movements of a cohort against real MySQL and the real schema: the two ledgers and the item
 * history merged newest first with the student of each row, the same item kinds as the student item
 * history, the filters, the paging, and another cohort or organization never leaking in. Also the
 * item counts of the summary.
 *
 * <p>The MySQL container is shared: the test deletes every row it created.</p>
 */
class CourseMovementsRepositoryMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final String ORGANIZATION = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final String OTHER_ORGANIZATION = "22222222-2222-4222-8222-222222222222";
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    private static final TimeZone ARGENTINA = TimeZone.getTimeZone("America/Argentina/Buenos_Aires");
    private static final Instant T1 = Instant.parse("2026-10-05T10:00:00Z");
    private static final Instant T2 = Instant.parse("2026-10-06T10:00:00Z");
    private static final Instant T3 = Instant.parse("2026-10-07T10:00:00Z");
    private static final Instant T4 = Instant.parse("2026-10-08T10:00:00Z");
    private static final Instant T5 = Instant.parse("2026-10-09T10:00:00Z");
    private static final Instant T6 = Instant.parse("2026-10-10T10:00:00Z");

    @Autowired
    private CourseMovementsRepository repository;

    @Autowired
    private CourseEconomyRepository economy;

    @Autowired
    private JdbcTemplate jdbc;

    private final List<UUID> accounts = new ArrayList<>();
    private String cohort;
    private String studentA;
    private String studentB;
    private String credit;
    private String reversal;
    private String purchase;
    private String deduct;
    private String acquired;
    private String spent;

    @BeforeEach
    void createCohort() {
        cohort = UUID.randomUUID().toString();
        studentA = UUID.randomUUID().toString();
        studentB = UUID.randomUUID().toString();
        UUID first = account(cohort, studentA, true);
        credit = coins(first, "100.00", "CHALLENGE_CREDIT", null, null, T1);
        purchase = coins(first, "-30.00", "DIRECT_PURCHASE_DEBIT", null, null, T3);
        reversal = coins(first, "-100.00", "COINS_REVERSAL", credit, "PROFESSOR", T5);
        UUID second = account(cohort, studentB, true);
        deduct = lives(second, -1, "CHALLENGE_DEDUCT", T2);
        UUID shield = item(second, "AVAILABLE", 2, 1, null, null);
        acquired = transition(second, shield, null, "ACQUIRED", null, "AVAILABLE", false, 2, T4);
        // A reservation and a closure that spent nothing are not movements of the item history.
        String attempt = UUID.randomUUID().toString();
        transition(second, shield, attempt, "RESERVED", "EQUIPPED", "RESERVED", false, 2, T4.plusSeconds(60));
        spent = transition(second, shield, attempt, "RESOLVED", "RESERVED", "AVAILABLE", true, 1, T6);
        transition(second, shield, UUID.randomUUID().toString(), "RESOLVED", "RESERVED", "AVAILABLE", false, 1,
                T6.plusSeconds(60));
        // State counts: A has one item per state, an inactive account is left out.
        item(first, "AVAILABLE", 1, 1, null, null);
        item(first, "EQUIPPED", 1, 1, null, "PRACTICAL");
        item(first, "EQUIPPED", 1, 1, null, "PRACTICAL");
        item(first, "CONSUMED", 1, 0, UUID.randomUUID().toString(), null);
        item(account(cohort, UUID.randomUUID().toString(), false), "AVAILABLE", 1, 1, null, null);
        // Another cohort, same days.
        UUID noise = account(UUID.randomUUID().toString(), UUID.randomUUID().toString(), true);
        coins(noise, "999.00", "CHALLENGE_CREDIT", null, null, T6);
        lives(noise, -1, "CHALLENGE_DEDUCT", T6);
    }

    /** Fixture-only DELETE: the application never deletes ledger entries, items or accounts. */
    @AfterEach
    void deleteCreatedData() {
        for (UUID id : accounts) {
            String account = id.toString();
            jdbc.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", account);
            jdbc.update("DELETE FROM inventory_items WHERE account_id = ?", account);
            LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", account);
            LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", account);
            LedgerCleanup.delete(jdbc, "DELETE FROM lives_ledgers WHERE account_id = ?", account);
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account);
        }
        accounts.clear();
    }

    @Test
    void listsTheThreeLedgersNewestFirstWithTheStudentOfEachRow() {
        CourseMovementsQuery all = query(0, 20, null, null, null, null, null);

        List<CourseMovementEntry> page = repository.findPage(cohort, all);

        assertEquals(List.of(spent, reversal, acquired, purchase, deduct, credit), ids(page));
        assertEquals(List.of(studentB, studentA, studentB, studentA, studentB, studentA),
                page.stream().map(CourseMovementEntry::studentId).toList());
        assertEquals(6, repository.count(cohort, all));

        CourseMovementEntry spentItem = page.get(0);
        assertEquals(MovementResource.ITEMS, spentItem.resource());
        assertEquals(ItemTransitionType.RESOLVED, spentItem.item().movementType());
        assertEquals(1, spentItem.item().remainingUsesAfter());
        assertEquals(2, spentItem.item().maxCharges());
        assertEquals("Escudo", spentItem.item().itemName());
        assertEquals(T6, spentItem.item().createdDatetime());

        CourseMovementEntry reversalEntry = page.get(1);
        assertEquals(ActorRole.PROFESSOR, reversalEntry.requestedByRole());
        assertEquals(credit, reversalEntry.coins().reversionOfId().toString());

        CourseMovementEntry creditEntry = page.get(5);
        assertEquals(reversal, creditEntry.coins().reversedByEntryId().toString());
        assertNull(creditEntry.requestedByRole());
        assertEquals(0, new BigDecimal("100.00").compareTo(creditEntry.coins().amount()));
        assertEquals(T1, creditEntry.coins().createdDatetime());

        CourseMovementEntry deductEntry = page.get(4);
        assertEquals(-1, deductEntry.lives().quantity());
        assertEquals(T2, deductEntry.lives().createdDatetime().toInstant());
        assertNull(deductEntry.coins());
        assertNull(deductEntry.item());
    }

    @Test
    void aLaterPageKeepsTheSameOrder() {
        CourseMovementsQuery second = query(1, 4, null, null, null, null, null);

        assertEquals(List.of(deduct, credit), ids(repository.findPage(cohort, second)));
        assertEquals(6, repository.count(cohort, second));
    }

    @Test
    void aPageWhoseOffsetOverflowsAnIntIsEmpty() {
        CourseMovementsQuery farAway = query(Integer.MAX_VALUE, 100, null, null, null, null, null);

        assertTrue(repository.findPage(cohort, farAway).isEmpty());
        assertEquals(6, repository.count(cohort, farAway));
    }

    @Test
    void theFiltersAddUp() {
        assertEquals(List.of(deduct), ids(repository.findPage(cohort,
                query(0, 20, null, null, List.of("LIVES"), null, null))));
        assertEquals(List.of(reversal), ids(repository.findPage(cohort,
                query(0, 20, null, null, null, List.of("COINS_REVERSAL", "LIFE_REVERSAL"), null))));
        assertEquals(List.of(spent, acquired, deduct), ids(repository.findPage(cohort,
                query(0, 20, null, null, null, null, List.of(studentB)))));
        assertEquals(List.of(reversal, acquired, purchase), ids(repository.findPage(cohort,
                query(0, 20, T3, T6, null, null, null))));
        assertEquals(List.of(spent), ids(repository.findPage(cohort,
                query(0, 20, null, null, List.of("ITEMS"), List.of("RESOLVED"), null))));
    }

    @Test
    void withMatchAnyAResourceOrATypeIsEnoughAndWithoutItBothAreNeeded() {
        CourseMovementsQuery livesOrReversal = query(0, 20, null, null, List.of("LIVES"),
                List.of("COINS_REVERSAL"), null);
        CourseMovementsQuery itemsOrPurchase = query(0, 20, null, null, List.of("ITEMS"),
                List.of("DIRECT_PURCHASE_DEBIT"), null).matching("any");

        assertEquals(List.of(), ids(repository.findPage(cohort, livesOrReversal)));
        assertEquals(List.of(reversal, deduct), ids(repository.findPage(cohort, livesOrReversal.matching("ANY"))));
        assertEquals(2, repository.count(cohort, livesOrReversal.matching("any")));
        assertEquals(List.of(spent, acquired, purchase), ids(repository.findPage(cohort, itemsOrPurchase)));
        assertEquals(3, repository.count(cohort, itemsOrPurchase));
    }

    @Test
    void theCoinsFiltersKeepTheCoinsEntriesOfThatSideAndSize() {
        assertEquals(List.of(credit), ids(repository.findPage(cohort, coinsQuery("credit", null, null))));
        assertEquals(List.of(reversal, purchase), ids(repository.findPage(cohort, coinsQuery("DEBIT", null, null))));
        assertEquals(List.of(reversal, credit), ids(repository.findPage(cohort, coinsQuery(null, "50", null))));
        assertEquals(List.of(purchase), ids(repository.findPage(cohort, coinsQuery("debit", null, "50"))));
        assertEquals(3, repository.count(cohort, coinsQuery(null, "30", "100")),
                "30 to 100 takes the three coins entries; lives and items have no amount");
        assertEquals(List.of(), ids(repository.findPage(cohort,
                query(0, 20, null, null, List.of("LIVES"), null, null)
                        .withCoins(CoinsAmountFilter.of("credit", null, null)))));
    }

    private static CourseMovementsQuery coinsQuery(String direction, String min, String max) {
        return query(0, 20, null, null, null, null, null).withCoins(CoinsAmountFilter.of(direction, min, max));
    }

    /**
     * A two-hour window around each entry, read with the JVM in UTC and in Argentina: a binding that
     * shifted the bound by the JVM offset (three hours) would leave the entry out, in either
     * direction. The zone is pinned so the test guards it on a UTC machine too.
     */
    @Test
    void aNarrowWindowFindsTheEntryOfEachLedgerOnAnyJvmZone() {
        for (TimeZone zone : List.of(UTC, ARGENTINA)) {
            inZone(zone, () -> {
                assertEquals(List.of(purchase), ids(repository.findPage(cohort, around(T3))), zone.getID());
                assertEquals(List.of(deduct), ids(repository.findPage(cohort, around(T2))), zone.getID());
                assertEquals(List.of(acquired), ids(repository.findPage(cohort, around(T4))), zone.getID());
                assertEquals(1, repository.count(cohort, around(T2)), zone.getID());
            });
        }
    }

    @Test
    void aChestRewardIsAMovementOfTheCohort() {
        UUID account = account(cohort, UUID.randomUUID().toString(), true);
        String chest = coins(account, "40.00", "CHEST_REWARD_CREDIT", null, null, T6.plusSeconds(120));

        assertEquals(List.of(chest), ids(repository.findPage(cohort,
                query(0, 20, null, null, null, List.of("CHEST_REWARD_CREDIT"), null))));
        CourseMovementEntry newest = repository.findPage(cohort, query(0, 20, null, null, null, null, null)).get(0);
        assertEquals(chest, newest.coins().id().toString());
        assertEquals(0, new BigDecimal("40.00").compareTo(newest.coins().amount()));
        assertEquals(7, repository.count(cohort, query(0, 20, null, null, null, null, null)));
    }

    @Test
    void requestedByKeepsOnlyWhatThatPersonPerformedAndNeverAnItem() {
        CourseMovementsQuery byUser = CourseMovementsQuery.of(0, 20, null, null, null, null, null).performedBy(List.of(USER));
        CourseMovementsQuery bySomeoneElse = CourseMovementsQuery.of(0, 20, null, null, null, null, null)
                .performedBy(List.of(UUID.randomUUID().toString()));
        CourseMovementsQuery itemsByUser = CourseMovementsQuery.of(0, 20, null, null, List.of("ITEMS"), null, null)
                .performedBy(List.of(USER));

        assertEquals(List.of(reversal), ids(repository.findPage(cohort, byUser)));
        assertEquals(1, repository.count(cohort, byUser));
        assertTrue(repository.findPage(cohort, bySomeoneElse).isEmpty());
        assertEquals(0, repository.count(cohort, itemsByUser));
    }

    @Test
    void aLedgerWithoutAnyOfTheAskedTypesIsNotRead() {
        CourseMovementsQuery itemsByCoinType = query(0, 20, null, null, List.of("ITEMS"),
                List.of("CHALLENGE_CREDIT"), null);

        assertTrue(repository.findPage(cohort, itemsByCoinType).isEmpty());
        assertEquals(0, repository.count(cohort, itemsByCoinType));
    }

    @Test
    void anotherOrganizationNeverSeesTheCohort() {
        CourseMovementsQuery all = query(0, 20, null, null, null, null, null);
        try (OrganizationContext.Scope scope = OrganizationContext.open(OTHER_ORGANIZATION)) {
            assertEquals(0, repository.count(cohort, all));
            assertTrue(repository.findPage(cohort, all).isEmpty());
        }
        try (OrganizationContext.Scope scope = OrganizationContext.open(ORGANIZATION)) {
            assertEquals(6, repository.count(cohort, all));
        }
    }

    @Test
    void theItemsOfTheSummaryCountTheActiveAccountsByStateNow() {
        assertEquals(new EconomyItemsSummary(2, 2, 0, 1, 0), economy.countItems(cohort));
        try (OrganizationContext.Scope scope = OrganizationContext.open(OTHER_ORGANIZATION)) {
            assertEquals(new EconomyItemsSummary(0, 0, 0, 0, 0), economy.countItems(cohort));
        }
    }

    private static CourseMovementsQuery query(int page, int size, Instant from, Instant to, List<String> resources,
                                              List<String> types, List<String> students) {
        return CourseMovementsQuery.of(page, size, zoned(from), zoned(to), resources, types, students);
    }

    private static void inZone(TimeZone zone, Runnable action) {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(zone);
        try {
            action.run();
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    private static CourseMovementsQuery around(Instant at) {
        return query(0, 20, at.minusSeconds(3600), at.plusSeconds(3600), null, null, null);
    }

    private static ZonedDateTime zoned(Instant instant) {
        return instant == null ? null : instant.atZone(ZoneOffset.UTC);
    }

    private static List<String> ids(List<CourseMovementEntry> page) {
        return page.stream().map(entry -> switch (entry.resource()) {
            case COINS -> entry.coins().id().toString();
            case LIVES -> entry.lives().id().toString();
            case ITEMS -> entry.item().id().toString();
        }).toList();
    }

    private UUID account(String cohortId, String student, boolean active) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id,"
                        + " total_balance, reserved_balance, current_lives, total_lives_lost, is_active, created_user,"
                        + " last_updated_user) VALUES (?, ?, ?, ?, ?, 0, 0, 3, 0, ?, ?, ?)",
                id.toString(), ORGANIZATION, student, cohortId, UUID.randomUUID().toString(), active, USER, USER);
        accounts.add(id);
        return id;
    }

    private String coins(UUID account, String amount, String type, String reversionOf, String role, Instant at) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO coins_ledgers (id, account_id, amount, balance_after, movement_type,"
                        + " source_reference_id, reversion_of_id, performed_by_actor_id, performed_by_actor_role,"
                        + " description, created_datetime, created_user, last_updated_datetime, last_updated_user)"
                        + " VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, account.toString(), new BigDecimal(amount), type, UUID.randomUUID().toString(), reversionOf,
                role == null ? null : USER, role, role == null ? null : "Entrega duplicada", Timestamp.from(at),
                USER, Timestamp.from(at), USER);
        return id;
    }

    // Same binding as LivesLedgerEntryEntity: a JVM LocalDateTime the UTC session stores in UTC.
    private String lives(UUID account, int quantity, String type, Instant at) {
        String id = UUID.randomUUID().toString();
        Timestamp local = Timestamp.valueOf(LocalDateTime.ofInstant(at, ZoneId.systemDefault()));
        jdbc.update("INSERT INTO lives_ledgers (id, account_id, quantity, lives_after, movement_type,"
                        + " source_reference_id, created_datetime, created_user, last_updated_datetime,"
                        + " last_updated_user) VALUES (?, ?, ?, 2, ?, ?, ?, ?, ?, ?)",
                id, account.toString(), quantity, type, UUID.randomUUID().toString(), local, USER, local, USER);
        return id;
    }

    private UUID item(UUID account, String status, int maxCharges, int remaining, String consumedBy, String row) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type, item_effect,"
                        + " applicable_challenge_scope, order_id, status, equipped_row, max_charges, remaining_uses,"
                        + " consumed_challenge_id, created_user, last_updated_user)"
                        + " VALUES (?, ?, ?, 'Escudo', 'SHIELD', 'ABSORB_FAILURE', 'ALL', ?, ?, ?, ?, ?, ?, ?, ?)",
                id.toString(), account.toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                status, row, maxCharges, remaining, consumedBy, USER, USER);
        return id;
    }

    // Same binding as the lives ledger: inventory_item_transitions keeps a JVM LocalDateTime too.
    private String transition(UUID account, UUID item, String challenge, String type, String from, String to,
                              boolean chargeSpent, int remainingAfter, Instant at) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO inventory_item_transitions (id, account_id, item_id, challenge_id, transition_type,"
                        + " from_status, to_status, charge_spent, remaining_uses_after, created_datetime, created_user,"
                        + " last_updated_user) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, account.toString(), item.toString(), challenge, type, from, to, chargeSpent, remainingAfter,
                Timestamp.valueOf(LocalDateTime.ofInstant(at, ZoneId.systemDefault())), USER, USER);
        return id;
    }
}
