package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantConcept;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesFilter;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesQuery;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOperation;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinGrantEntriesRepository;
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
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The manual grants of an organization against MySQL: one row per student, void state from the reversal. */
class CoinGrantEntriesRepositoryMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String PROFESSOR = "11111111-1111-1111-1111-111111111111";
    private static final String ADMIN = "33333333-3333-4333-8333-333333333333";
    private static final String ORGANIZATION = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final Instant T1 = Instant.parse("2026-11-01T10:00:00Z");
    private static final Instant T2 = Instant.parse("2026-11-02T10:00:00Z");
    private static final Instant T3 = Instant.parse("2026-11-03T10:00:00Z");
    private static final Instant T4 = Instant.parse("2026-11-04T10:00:00Z");

    @Autowired
    private CoinGrantEntriesRepository repository;
    @Autowired
    private JdbcTemplate jdbc;

    private final List<UUID> accounts = new ArrayList<>();
    private String cohortA;
    private String cohortB;
    private String studentA;
    private String grant;
    private String creditA;
    private String creditB;
    private String debit;
    private String voidOfDebit;

    @BeforeEach
    void createGrants() {
        cohortA = UUID.randomUUID().toString();
        cohortB = UUID.randomUUID().toString();
        studentA = UUID.randomUUID().toString();
        grant = UUID.randomUUID().toString();
        UUID accountA = account(ORGANIZATION, cohortA, studentA);
        UUID accountB = account(ORGANIZATION, cohortA, UUID.randomUUID().toString());
        UUID other = account(ORGANIZATION, cohortB, UUID.randomUUID().toString());
        // One grant to two students: two rows with the same grant_id.
        creditA = coins(accountA, "50.00", "MANUAL_GRANT_CREDIT", grant, null, PROFESSOR, "PROFESSOR",
                "Participación en clase", T1);
        creditB = coins(accountB, "50.00", "MANUAL_GRANT_CREDIT", grant, null, PROFESSOR, "PROFESSOR",
                "Participación en clase", T1);
        debit = coins(other, "-20.00", "MANUAL_GRANT_DEBIT", UUID.randomUUID().toString(), null, ADMIN, "ADMIN",
                "Ajuste por un error de carga", T2);
        voidOfDebit = coins(other, "20.00", "COINS_REVERSAL", debit, debit, ADMIN, "ADMIN", "Anulado", T3);
        // Not a manual grant, and a grant of another organization: never listed.
        coins(accountA, "100.00", "CHALLENGE_CREDIT", UUID.randomUUID().toString(), null, null, null, null, T4);
        UUID foreign = account(TestOrganizations.OTHER, cohortA, UUID.randomUUID().toString());
        coins(foreign, "10.00", "MANUAL_GRANT_CREDIT", UUID.randomUUID().toString(), null, ADMIN, "ADMIN",
                "Participación en clase", T4);
    }

    /** Fixture-only DELETE: the application never deletes ledger entries or accounts. */
    @AfterEach
    void deleteCreatedData() {
        for (UUID id : accounts) {
            String account = id.toString();
            LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", account);
            LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", account);
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account);
        }
        accounts.clear();
    }

    @Test
    void listsEveryStudentOfEachGrantOfTheOrganizationNewestFirst() {
        List<CoinGrantEntryResponse> page = repository.findPage(ORGANIZATION, query(null, null, null, null, null));

        assertEquals(List.of(debit, creditB, creditA).size(), page.size());
        assertEquals(debit, page.get(0).ledgerEntryId().toString());
        assertEquals(3, repository.count(ORGANIZATION, query(null, null, null, null, null)));
        assertTrue(page.stream().filter(entry -> !entry.ledgerEntryId().toString().equals(debit))
                .allMatch(entry -> grant.equals(entry.grantId())));
    }

    @Test
    void aGrantReadsItsConceptOperationAndWhoMadeIt() {
        CoinGrantEntryResponse entry = repository.findPage(ORGANIZATION, query(null, null, studentA, null, null))
                .get(0);

        assertEquals(creditA, entry.ledgerEntryId().toString());
        assertEquals(cohortA, entry.courseId());
        assertEquals(CoinGrantOperation.CREDIT, entry.operation());
        assertEquals(0, new BigDecimal("50.00").compareTo(entry.amount()));
        assertEquals(CoinGrantConcept.CLASS_PARTICIPATION, entry.concept());
        assertEquals("Participación en clase", entry.conceptLabel());
        assertNull(entry.reason());
        assertEquals(UUID.fromString(PROFESSOR), entry.requestedBy());
        assertEquals(ActorRole.PROFESSOR, entry.requestedByRole());
        assertEquals(T1, entry.createdDatetime());
        assertFalse(entry.voided());
        assertNull(entry.voidEntryId());
    }

    @Test
    void aVoidedGrantSaysWhenAndByWhomFromItsReversalEntry() {
        CoinGrantEntryResponse entry = repository.findPage(ORGANIZATION, query(null, null, null, null, true)).get(0);

        assertEquals(debit, entry.ledgerEntryId().toString());
        assertEquals(CoinGrantOperation.DEBIT, entry.operation());
        assertEquals(CoinGrantConcept.OTHER, entry.concept());
        assertEquals("Ajuste por un error de carga", entry.reason());
        assertTrue(entry.voided());
        assertEquals(T3, entry.voidedDatetime());
        assertEquals(UUID.fromString(ADMIN), entry.voidedBy());
        assertEquals(voidOfDebit, entry.voidEntryId().toString());
        assertEquals(2, repository.count(ORGANIZATION, query(null, null, null, null, false)));
    }

    @Test
    void theFiltersAddUp() {
        assertEquals(2, repository.count(ORGANIZATION, query(cohortA, null, null, null, null)));
        assertEquals(1, repository.count(ORGANIZATION, query(null, ADMIN, null, null, null)));
        assertEquals(1, repository.count(ORGANIZATION, query(null, null, null, "DEBIT", null)));
        assertEquals(0, repository.count(ORGANIZATION, query(cohortB, PROFESSOR, null, null, null)));
        CoinGrantEntriesQuery window = CoinGrantEntriesQuery.of(0, 10, T2.atZone(ZoneOffset.UTC),
                T3.atZone(ZoneOffset.UTC), CoinGrantEntriesFilter.NONE);
        assertEquals(List.of(debit), repository.findPage(ORGANIZATION, window).stream()
                .map(entry -> entry.ledgerEntryId().toString()).toList());
    }

    @Test
    void anotherOrganizationSeesOnlyItsOwnGrants() {
        assertEquals(1, repository.count(TestOrganizations.OTHER, query(null, null, null, null, null)));
        assertEquals(0, repository.count(TestOrganizations.OTHER, query(cohortB, null, null, null, null)));
    }

    @Test
    void aSecondPageKeepsTheOrder() {
        CoinGrantEntriesQuery second = CoinGrantEntriesQuery.of(1, 2, null, null, CoinGrantEntriesFilter.NONE);

        assertEquals(1, repository.findPage(ORGANIZATION, second).size());
    }

    private static CoinGrantEntriesQuery query(String course, String requestedBy, String student, String operation,
                                               Boolean voided) {
        return CoinGrantEntriesQuery.of(0, 10, null, null,
                new CoinGrantEntriesFilter(course, requestedBy, student, operation, voided));
    }

    private UUID account(String organization, String cohort, String student) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id,"
                        + " total_balance, reserved_balance, current_lives, total_lives_lost, is_active, created_user,"
                        + " last_updated_user) VALUES (?, ?, ?, ?, ?, 0, 0, 3, 0, TRUE, ?, ?)",
                id.toString(), organization, student, cohort, UUID.randomUUID().toString(), PROFESSOR, PROFESSOR);
        accounts.add(id);
        return id;
    }

    @SuppressWarnings("PMD.ExcessiveParameterList") // one parameter per column of the fixture
    private String coins(UUID account, String amount, String type, String reference, String reversionOf,
                         String actor, String role, String description, Instant at) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO coins_ledgers (id, account_id, amount, balance_after, movement_type,"
                        + " source_reference_id, reversion_of_id, performed_by_actor_id, performed_by_actor_role,"
                        + " description, created_datetime, created_user, last_updated_datetime, last_updated_user)"
                        + " VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, account.toString(), new BigDecimal(amount), type, reference, reversionOf, actor, role, description,
                Timestamp.from(at), PROFESSOR, Timestamp.from(at), PROFESSOR);
        return id;
    }
}
