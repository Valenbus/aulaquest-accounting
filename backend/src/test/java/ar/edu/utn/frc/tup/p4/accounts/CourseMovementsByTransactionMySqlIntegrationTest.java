package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CoinsAmountFilter;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementEntry;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;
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
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The movements of a cohort paged by transaction (tpi-accounting#456), against real MySQL: a page
 * holds whole transactions, a transaction is dated by its first entry, which the window applies to,
 * it is listed whole when any of its entries matches the filters, each rectification is a
 * transaction of its own and a collective goal is one transaction per student.
 *
 * <p>Nine transactions, newest first entry first: A's manual grant, A's reversal of attempt X, the
 * rectifications 3 and 2 of X, the collective goal G of B and of A, the closure of X (its coins and
 * the charge it spent), B's life purchase O2 (debit, and the life hours later) and A's item purchase
 * O1 (the item first, then the debit, as Mercado sends them). The MySQL container is shared: the test
 * deletes every row it created.</p>
 */
class CourseMovementsByTransactionMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final String ORGANIZATION = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final Instant T1 = Instant.parse("2026-10-05T10:00:00Z");
    private static final Instant T2 = Instant.parse("2026-10-06T10:00:00Z");
    private static final Instant T3 = Instant.parse("2026-10-07T10:00:00Z");
    private static final Instant T4 = Instant.parse("2026-10-08T10:00:00Z");
    private static final Instant T5 = Instant.parse("2026-10-09T10:00:00Z");
    private static final Instant T6 = Instant.parse("2026-10-10T10:00:00Z");
    private static final String OTHER_ORGANIZATION = "22222222-2222-4222-8222-222222222222";
    private static final String GROUP = "transaction";

    @Autowired
    private CourseMovementsRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    private final List<UUID> accounts = new ArrayList<>();
    private String cohort;
    private String studentB;
    private String orderOne;
    private String orderTwo;
    private String goal;
    private String attempt;
    private String acquired;
    private String debitOne;
    private String debitTwo;
    private String lifeCredit;
    private String goalA;
    private String goalB;
    private String credit;
    private String spent;
    private String adjustmentTwo;
    private String adjustmentThree;
    private String reversal;
    private String grant;

    @BeforeEach
    void createCohort() {
        cohort = UUID.randomUUID().toString();
        studentB = UUID.randomUUID().toString();
        orderOne = UUID.randomUUID().toString();
        orderTwo = UUID.randomUUID().toString();
        goal = UUID.randomUUID().toString();
        attempt = UUID.randomUUID().toString();
        UUID first = account(UUID.randomUUID().toString());
        UUID second = account(studentB);

        UUID shield = item(first, orderOne);
        acquired = transition(first, shield, null, "ACQUIRED", null, "AVAILABLE", false, 2, T1);
        debitOne = coins(first, "-30.00", "DIRECT_PURCHASE_DEBIT", orderOne, null, null, T1.plusSeconds(5));
        debitTwo = coins(second, "-20.00", "DIRECT_PURCHASE_DEBIT", orderTwo, null, null, T1.plusSeconds(60));
        lifeCredit = lives(second, orderTwo, T6);
        credit = coins(first, "50.00", "CHALLENGE_CREDIT", attempt, null, null, T2);
        spent = transition(first, shield, attempt, "RESOLVED", "RESERVED", "AVAILABLE", true, 1, T2.plusSeconds(1));
        goalA = coins(first, "-10.00", "COLLECTIVE_PURCHASE_DEBIT", goal, null, null, T3);
        goalB = coins(second, "-10.00", "COLLECTIVE_PURCHASE_DEBIT", goal, null, null, T3.plusSeconds(10));
        adjustmentTwo = coins(first, "-50.00", "CHALLENGE_ADJUSTMENT_DEBIT", attempt, 2, null, T4);
        adjustmentThree = coins(first, "50.00", "CHALLENGE_ADJUSTMENT_CREDIT", attempt, 3, null, T5);
        reversal = coins(first, "-50.00", "COINS_REVERSAL", attempt, null, credit, T6.plusSeconds(10));
        grant = coins(first, "5.00", "MANUAL_GRANT_CREDIT", UUID.randomUUID().toString(), null, null,
                T6.plusSeconds(20));
        // Another cohort with the same references never joins.
        UUID noise = accountIn(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        coins(noise, "-30.00", "DIRECT_PURCHASE_DEBIT", orderOne, null, null, T1.plusSeconds(5));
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
    void eachPageHoldsWholeTransactionsAndCountsTransactions() {
        List<CourseMovementEntry> first = repository.findPage(cohort, grouped(0, 4, null, null, null, null, null));
        List<CourseMovementEntry> second = repository.findPage(cohort, grouped(1, 4, null, null, null, null, null));
        List<CourseMovementEntry> third = repository.findPage(cohort, grouped(2, 4, null, null, null, null, null));

        assertAll(
                () -> assertEquals(9, repository.count(cohort, grouped(0, 4, null, null, null, null, null))),
                () -> assertEquals(List.of(grant, reversal, adjustmentThree, adjustmentTwo), ids(first)),
                () -> assertEquals(List.of(goalB, goalA, spent, credit, lifeCredit, debitTwo), ids(second),
                        "the closure and the life purchase come whole, newest entry first"),
                () -> assertEquals(List.of(debitOne, acquired), ids(third)),
                () -> assertEquals(java.util.Arrays.asList(null, "undo:" + attempt, "fix:" + attempt + ":3",
                        "fix:" + attempt + ":2"), refs(first)),
                () -> assertEquals(List.of("order:" + goal, "order:" + goal, "attempt:" + attempt,
                        "attempt:" + attempt, "order:" + orderTwo, "order:" + orderTwo), refs(second)),
                () -> assertEquals(List.of("order:" + orderOne, "order:" + orderOne), refs(third)));
    }

    @Test
    void theWindowAppliesToTheFirstEntryOfEachTransaction() {
        Instant from = T6.minusSeconds(3600);
        Instant to = T6.plusSeconds(3600);

        List<CourseMovementEntry> late = repository.findPage(cohort, grouped(0, 20, from, to, null, null, null));

        assertAll(
                () -> assertEquals(List.of(grant, reversal), ids(late),
                        "the life of O2 is in the window, but its purchase started before it"),
                () -> assertEquals(2, repository.count(cohort, grouped(0, 20, from, to, null, null, null))));

        List<CourseMovementEntry> early = repository.findPage(cohort,
                grouped(0, 20, T1, T1.plusSeconds(3600), null, null, null));
        assertEquals(List.of(lifeCredit, debitTwo, debitOne, acquired), ids(early),
                "a purchase that started in the window comes whole, with the part after it");
    }

    @Test
    void aTransactionIsListedWholeWhenAnyOfItsEntriesMatches() {
        List<CourseMovementEntry> lifePurchases = repository.findPage(cohort,
                grouped(0, 20, null, null, null, List.of("LIFE_PURCHASE_CREDIT"), null));
        List<CourseMovementEntry> withItems = repository.findPage(cohort,
                grouped(0, 20, null, null, List.of("ITEMS"), null, null));

        assertAll(
                () -> assertEquals(List.of(lifeCredit, debitTwo), ids(lifePurchases)),
                () -> assertEquals(List.of(spent, credit, debitOne, acquired), ids(withItems)),
                () -> assertEquals(2, repository.count(cohort,
                        grouped(0, 20, null, null, List.of("ITEMS"), null, null))));
    }

    @Test
    void aStudentFilterKeepsTheTransactionsOfThatStudent() {
        List<CourseMovementEntry> page = repository.findPage(cohort,
                grouped(0, 20, null, null, null, null, List.of(studentB)));

        assertEquals(List.of(goalB, lifeCredit, debitTwo), ids(page));
    }

    @Test
    void byEntryThePageIsUnchangedAndEveryRowNamesItsTransaction() {
        CourseMovementsQuery byEntry = CourseMovementsQuery.of(0, 4, null, null, null, null, null);

        List<CourseMovementEntry> page = repository.findPage(cohort, byEntry);

        assertAll(
                () -> assertEquals(12, repository.count(cohort, byEntry)),
                () -> assertEquals(List.of(grant, reversal, lifeCredit, adjustmentThree), ids(page)),
                () -> assertNull(page.get(0).transactionRef(), "a manual grant joins nothing"),
                () -> assertEquals("order:" + orderTwo, page.get(2).transactionRef()));
    }

    @Test
    void anotherOrganizationNeverSeesTheTransactionsOfTheCohort() {
        CourseMovementsQuery all = grouped(0, 20, null, null, null, null, null);
        try (OrganizationContext.Scope scope = OrganizationContext.open(OTHER_ORGANIZATION)) {
            assertEquals(0, repository.count(cohort, all));
            assertTrue(repository.findPage(cohort, all).isEmpty());
        }
        try (OrganizationContext.Scope scope = OrganizationContext.open(ORGANIZATION)) {
            assertEquals(9, repository.count(cohort, all));
        }
    }

    @Test
    void anItemRevocationUndoesItsOrderAndARestoredChargeJoinsTheReversalOfItsAttempt() {
        UUID first = accounts.get(0);
        String revokedOrder = UUID.randomUUID().toString();
        UUID revokedItem = item(first, revokedOrder);
        String acquiredAgain = transition(first, revokedItem, null, "ACQUIRED", null, "AVAILABLE", false, 2,
                T6.plusSeconds(30));
        String revoked = transition(first, revokedItem, null, "REVOKED", "AVAILABLE", "REVOKED", false, 2,
                T6.plusSeconds(40));
        UUID shield = UUID.fromString(jdbc.queryForObject("SELECT item_id FROM inventory_item_transitions"
                + " WHERE id = ?", String.class, spent));
        String restored = transition(first, shield, attempt, "CHARGE_RESTORED", "AVAILABLE", "AVAILABLE", false, 2,
                T6.plusSeconds(50));

        List<CourseMovementEntry> page = repository.findPage(cohort, grouped(0, 4, null, null, null, null, null));

        // The restored charge joins the coins reversal of the same attempt: one undo, dated by the
        // reversal, its first entry.
        assertAll(
                () -> assertEquals(List.of(revoked, acquiredAgain, grant, restored, reversal), ids(page)),
                () -> assertEquals(java.util.Arrays.asList("undo:" + revokedOrder, "order:" + revokedOrder, null,
                        "undo:" + attempt, "undo:" + attempt), refs(page)));
    }

    @Test
    void requestedByListsWholeTheTransactionsWithAnEntryThatPersonPerformed() {
        UUID shield = UUID.fromString(jdbc.queryForObject("SELECT item_id FROM inventory_item_transitions"
                + " WHERE id = ?", String.class, spent));
        String restored = transition(accounts.get(0), shield, attempt, "CHARGE_RESTORED", "AVAILABLE", "AVAILABLE",
                false, 2, T6.plusSeconds(50));
        CourseMovementsQuery byUser = grouped(0, 20, null, null, null, null, null).performedBy(List.of(USER));
        CourseMovementsQuery bySomeoneElse = grouped(0, 20, null, null, null, null, null)
                .performedBy(List.of(UUID.randomUUID().toString()));
        CourseMovementsQuery itemsByUser = grouped(0, 20, null, null, List.of("ITEMS"), null, null)
                .performedBy(List.of(USER));

        // The restored charge has no person, but its undo has the reversal USER asked for: it comes along.
        assertAll(
                () -> assertEquals(List.of(grant, restored, reversal), ids(repository.findPage(cohort, byUser))),
                () -> assertEquals(2, repository.count(cohort, byUser)),
                () -> assertTrue(repository.findPage(cohort, bySomeoneElse).isEmpty()),
                () -> assertEquals(0, repository.count(cohort, bySomeoneElse)),
                () -> assertTrue(repository.findPage(cohort, itemsByUser).isEmpty(),
                        "an item movement never matches who performed it"),
                () -> assertEquals(0, repository.count(cohort, itemsByUser)));
    }

    @Test
    void theCoinsFiltersCompareTheNetCoinsOfTheWholeTransaction() {
        CourseMovementsQuery credits = grouped(0, 20, null, null, null, null, null)
                .withCoins(CoinsAmountFilter.of("credit", null, null));
        CourseMovementsQuery bigDebits = grouped(0, 20, null, null, null, null, null)
                .withCoins(CoinsAmountFilter.of("debit", "30", null));

        // The closure nets +50 and brings its spent charge; the life purchase nets -20 and is left out.
        assertAll(
                () -> assertEquals(List.of(grant, adjustmentThree, spent, credit),
                        ids(repository.findPage(cohort, credits))),
                () -> assertEquals(3, repository.count(cohort, credits)),
                () -> assertEquals(List.of(reversal, adjustmentTwo, debitOne, acquired),
                        ids(repository.findPage(cohort, bigDebits))),
                () -> assertEquals(3, repository.count(cohort, bigDebits)));
    }

    @Test
    void withMatchAnyATransactionWithALivesEntryOrACreditIsListed() {
        CourseMovementsQuery livesOrCredit = grouped(0, 20, null, null, List.of("LIVES"),
                List.of("CHALLENGE_CREDIT"), null).matching("any");

        assertAll(
                () -> assertEquals(List.of(spent, credit, lifeCredit, debitTwo),
                        ids(repository.findPage(cohort, livesOrCredit))),
                () -> assertEquals(2, repository.count(cohort, livesOrCredit)),
                () -> assertEquals(0, repository.count(cohort, grouped(0, 20, null, null, List.of("LIVES"),
                        List.of("CHALLENGE_CREDIT"), null)), "without match=any both filters are needed"));
    }

    private static CourseMovementsQuery grouped(int page, int size, Instant from, Instant to,
                                                List<String> resources, List<String> types, List<String> students) {
        return CourseMovementsQuery.of(page, size, zoned(from), zoned(to), resources, types, students)
                .groupedBy(GROUP);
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

    private static List<String> refs(List<CourseMovementEntry> page) {
        return page.stream().map(CourseMovementEntry::transactionRef).toList();
    }

    private UUID account(String student) {
        return accountIn(cohort, student);
    }

    private UUID accountIn(String cohortId, String student) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id,"
                        + " total_balance, reserved_balance, current_lives, total_lives_lost, is_active, created_user,"
                        + " last_updated_user) VALUES (?, ?, ?, ?, ?, 0, 0, 3, 0, TRUE, ?, ?)",
                id.toString(), ORGANIZATION, student, cohortId, UUID.randomUUID().toString(), USER, USER);
        accounts.add(id);
        return id;
    }

    private String coins(UUID account, String amount, String type, String reference, Integer revision,
                         String reversionOf, Instant at) {
        String id = UUID.randomUUID().toString();
        boolean actor = reversionOf != null || type.startsWith("MANUAL_GRANT");
        jdbc.update("INSERT INTO coins_ledgers (id, account_id, amount, balance_after, movement_type,"
                        + " source_reference_id, reversion_of_id, performed_by_actor_id, performed_by_actor_role,"
                        + " description, result_revision, created_datetime, created_user, last_updated_datetime,"
                        + " last_updated_user) VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, account.toString(), new BigDecimal(amount), type, reference, reversionOf,
                actor ? USER : null, actor ? "PROFESSOR" : null, actor ? "Motivo" : null, revision,
                Timestamp.from(at), USER, Timestamp.from(at), USER);
        return id;
    }

    // Same binding as LivesLedgerEntryEntity: a JVM LocalDateTime the UTC session stores in UTC.
    private String lives(UUID account, String order, Instant at) {
        String id = UUID.randomUUID().toString();
        Timestamp local = Timestamp.valueOf(LocalDateTime.ofInstant(at, ZoneId.systemDefault()));
        jdbc.update("INSERT INTO lives_ledgers (id, account_id, quantity, lives_after, movement_type,"
                        + " source_reference_id, created_datetime, created_user, last_updated_datetime,"
                        + " last_updated_user) VALUES (?, ?, 1, 3, 'LIFE_PURCHASE_CREDIT', ?, ?, ?, ?, ?)",
                id, account.toString(), order, local, USER, local, USER);
        return id;
    }

    private UUID item(UUID account, String order) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type, item_effect,"
                        + " applicable_challenge_scope, order_id, status, max_charges, remaining_uses,"
                        + " created_user, last_updated_user)"
                        + " VALUES (?, ?, ?, 'Escudo', 'SHIELD', 'ABSORB_FAILURE', 'ALL', ?, 'AVAILABLE', 2, 1, ?, ?)",
                id.toString(), account.toString(), UUID.randomUUID().toString(), order, USER, USER);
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
