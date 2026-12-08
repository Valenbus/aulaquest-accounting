package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantCommand;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOperation;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRejection;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantTarget;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantVoidOutcome;
import ar.edu.utn.frc.tup.p4.exceptions.coins.CoinGrantRejectedException;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantLimits;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantOrganizationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantService;
import ar.edu.utn.frc.tup.p4.services.coins.CourseBalanceService;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinGrantVoider;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinGrantWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/** Voiding a manual grant against MySQL: a compensating entry, never a change of the grant. */
@TestPropertySource(properties = {"app.coins.writer.enabled=true", "app.coins.grant.enabled=true",
    "app.coins.grant.allowed-roles=PROFESSOR,ADMIN", "app.coins.grant.allowed-targets=SINGLE,SELECTED",
    "app.coins.grant.debit-enabled=true"})
// This test drives the writer and the voider: authorization is in the service tests.
@MockitoBean(types = {CoinGrantService.class, CoinGrantOrganizationService.class, CourseBalanceService.class})
@MockitoBean(types = CoinGrantLimits.class)
class CoinGrantVoidMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {
    private static final UUID PROFESSOR = UUID.fromString(USER);
    private static final UUID ADMIN = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final BigDecimal FIFTY = new BigDecimal("50.00");

    @Autowired
    private CoinGrantLimits limits;
    @Autowired
    private CoinGrantWriter writer;
    @Autowired
    private CoinGrantVoider voider;

    private final String cohort = UUID.randomUUID().toString();
    private String student;
    private UUID account;

    @BeforeEach
    void createStudent() {
        when(limits.maxAmount()).thenReturn(new BigDecimal("1000000"));
        student = UUID.randomUUID().toString();
        account = createAccount(student, cohort);
    }

    private UUID grant(CoinGrantOperation operation) {
        CoinGrantCommand command = new CoinGrantCommand(UUID.randomUUID(), cohort, operation, FIFTY, "Clase 12",
                CoinGrantTarget.SINGLE, List.of(student), PROFESSOR, ActorRole.PROFESSOR);
        return writer.apply(command).response().applied().get(0).ledgerEntryId();
    }

    private void setBalance(String total, String reserved) {
        jdbcTemplate.update("UPDATE student_accounts SET total_balance = ?, reserved_balance = ? WHERE id = ?",
                new BigDecimal(total), new BigDecimal(reserved), account.toString());
    }

    private CoinGrantRejection rejection(UUID voidId, UUID entry) {
        return assertThrows(CoinGrantRejectedException.class,
                () -> voider.apply(voidId, cohort, entry, null, ADMIN, ActorRole.ADMIN)).getRejection();
    }

    @Test
    @DisplayName("voiding a credit writes a reversal that points at it and takes the coins back")
    void aCreditIsVoidedWithACompensatingEntry() {
        UUID entry = grant(CoinGrantOperation.CREDIT);

        CoinGrantVoidOutcome outcome = voider.apply(UUID.randomUUID(), cohort, entry, "Se cargó dos veces", ADMIN, ActorRole.ADMIN);

        assertFalse(outcome.replayed());
        assertTrue(outcome.entry().voided());
        assertEquals(ADMIN, outcome.entry().voidedBy());
        assertEquals(0, BigDecimal.ZERO.compareTo(persistedBalance(account)));
        assertEquals(entry.toString(), jdbcTemplate.queryForObject(
                "SELECT reversion_of_id FROM coins_ledgers WHERE id = ?", String.class,
                outcome.entry().voidEntryId().toString()));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?"
                + " AND event_type = 'MOVEMENT_REVERSED'", Integer.class, account.toString()));
    }

    @Test
    @DisplayName("voiding a debit gives the coins back")
    void aDebitIsVoidedAndTheCoinsComeBack() {
        setBalance("80.00", "0.00");
        UUID entry = grant(CoinGrantOperation.DEBIT);

        voider.apply(UUID.randomUUID(), cohort, entry, null, ADMIN, ActorRole.ADMIN);

        assertEquals(0, new BigDecimal("80.00").compareTo(persistedBalance(account)));
    }

    @Test
    @DisplayName("coins already spent or reserved are never taken back: nothing is written")
    void aCreditWhoseCoinsAreNoLongerAvailableIsRefused() {
        UUID entry = grant(CoinGrantOperation.CREDIT);
        setBalance("50.00", "20.00");
        int rows = ledgerRows(account);

        assertEquals(CoinGrantRejection.VOID_INSUFFICIENT_BALANCE, rejection(UUID.randomUUID(), entry));
        assertEquals(rows, ledgerRows(account));
        assertEquals(0, new BigDecimal("50.00").compareTo(persistedBalance(account)));
    }

    @Test
    @DisplayName("a grant is voided once; a retry with the same void id answers the first result")
    void aGrantIsVoidedOnceAndARetryAnswersTheFirstResult() {
        UUID entry = grant(CoinGrantOperation.CREDIT);
        UUID voidId = UUID.randomUUID();
        CoinGrantVoidOutcome first = voider.apply(voidId, cohort, entry, null, ADMIN, ActorRole.ADMIN);

        CoinGrantVoidOutcome retry = voider.apply(voidId, cohort, entry, null, ADMIN, ActorRole.ADMIN);

        assertTrue(retry.replayed());
        assertEquals(first.entry(), retry.entry());
        assertEquals(CoinGrantRejection.ALREADY_VOIDED, rejection(UUID.randomUUID(), entry));
    }

    @Test
    @DisplayName("a void id reused with another grant is a conflict")
    void aReusedVoidIdIsAConflict() {
        UUID voidId = UUID.randomUUID();
        voider.apply(voidId, cohort, grant(CoinGrantOperation.CREDIT), null, ADMIN, ActorRole.ADMIN);

        assertEquals(CoinGrantRejection.VOID_ID_CONFLICT, rejection(voidId, grant(CoinGrantOperation.CREDIT)));
    }

    @Test
    @DisplayName("only a manual grant of that cohort can be voided")
    void anEntryOfAnotherCohortOrKindIsNotFound() {
        UUID entry = grant(CoinGrantOperation.CREDIT);

        CoinGrantRejectedException other = assertThrows(CoinGrantRejectedException.class,
                () -> voider.apply(UUID.randomUUID(), UUID.randomUUID().toString(), entry, null, ADMIN, ActorRole.ADMIN));
        assertEquals(CoinGrantRejection.ENTRY_NOT_FOUND, other.getRejection());
        assertEquals(CoinGrantRejection.ENTRY_NOT_FOUND, rejection(UUID.randomUUID(), UUID.randomUUID()));
    }

    @Test
    @DisplayName("the professor who made a grant can void it")
    void theProfessorWhoMadeAGrantVoidsIt() {
        UUID entry = grant(CoinGrantOperation.CREDIT);

        CoinGrantVoidOutcome outcome = voider.apply(UUID.randomUUID(), cohort, entry, null, PROFESSOR,
                ActorRole.PROFESSOR);

        assertTrue(outcome.entry().voided());
        assertEquals(PROFESSOR, outcome.entry().voidedBy());
        assertEquals("PROFESSOR", jdbcTemplate.queryForObject(
                "SELECT performed_by_actor_role FROM coins_ledgers WHERE reversion_of_id = ?", String.class,
                entry.toString()));
    }

    @Test
    @DisplayName("another professor cannot void it, and nothing is written")
    void anotherProfessorCannotVoidIt() {
        UUID entry = grant(CoinGrantOperation.CREDIT);
        UUID otherProfessor = UUID.randomUUID();

        CoinGrantRejectedException refused = assertThrows(CoinGrantRejectedException.class,
                () -> voider.apply(UUID.randomUUID(), cohort, entry, null, otherProfessor, ActorRole.PROFESSOR));

        assertEquals(CoinGrantRejection.VOID_NOT_AUTHOR, refused.getRejection());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM coins_ledgers WHERE reversion_of_id = ?", Integer.class, entry.toString()));
    }
}
