package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.coinholds.CollectiveChargeService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.CollectiveChargeListener;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CollectiveChargeProcessor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * The batch charge of a collective goal against real MySQL 8, with the flag on.
 *
 * <p>Two things only this test can show. First, that the context starts at all with
 * app.holds.collective.enabled=true: every other test of the batch uses mocks or reads the
 * properties, so a wiring mistake (the missing Clock bean was one) stays hidden until someone
 * turns the flag on in the platform. Second, that the batch really moves money: the two
 * collective debit types reach the ENUM of coins_ledgers, which H2 cannot prove.</p>
 */
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.holds.collective.enabled=true",
        "app.coins.writer.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300"
})
class CollectiveChargeMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String MARKET = "market-service";
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final long GOAL_TTL_SECONDS = 3600;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private CollectiveChargeProcessor processor;

    @Autowired
    private CollectiveChargeListener listener;

    @Autowired
    private HoldTransactionService holds;

    @Autowired
    private AccountAccessService accounts;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcTemplate jdbc;

    private final List<UUID> createdAccounts = new ArrayList<>();
    private final List<String> commandIds = new ArrayList<>();
    private String course;
    private String goal;

    @BeforeEach
    void newGoal() {
        course = UUID.randomUUID().toString();
        goal = UUID.randomUUID().toString();
    }

    @AfterEach
    void deleteCreatedData() {
        commandIds.forEach(id -> jdbc.update("DELETE FROM processed_events WHERE event_id = ?", id));
        jdbc.update("DELETE FROM outbox_events WHERE partition_key LIKE ?", "%" + course + "%");
        for (UUID account : createdAccounts) {
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                    + "(SELECT id FROM coin_holds WHERE account_id = ?)", account.toString());
            LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        createdAccounts.clear();
        commandIds.clear();
    }

    @Test
    @DisplayName("el contexto arranca con el flag colectivo prendido")
    void theContextStartsWithTheCollectiveFlagOn() {
        // Getting here at all is the proof: a missing bean fails the context, not this method.
        assertEquals(1, context.getBeansOfType(CollectiveChargeService.class).size(),
                "the per-contribution write is wired");
        assertEquals(1, context.getBeansOfType(CollectiveChargeListener.class).size(),
                "the listener that receives the command from Market is wired");
    }

    @Test
    @DisplayName("una meta cumplida cobra a cada aportante con COLLECTIVE_PURCHASE_DEBIT")
    void aReachedGoalChargesEveryContributor() {
        UUID first = contribution("100.00", "30.00");
        UUID second = contribution("100.00", "45.00");

        charge(CollectiveSettlement.GOAL_REACHED, "75.00", first, second);

        assertAccount(first, "70.00", "0.00");
        assertAccount(second, "55.00", "0.00");
        assertDebit(first, "-30.00", "COLLECTIVE_PURCHASE_DEBIT");
        assertDebit(second, "-45.00", "COLLECTIVE_PURCHASE_DEBIT");
        assertEquals(2, committedHolds(), "every contribution is COMMITTED");
        assertEquals(1, replies("COLLECTIVE_PURCHASE_CONFIRMED"), "one reply for the whole batch");
    }

    @Test
    @DisplayName("una meta perdida cobra con COLLECTIVE_FORFEIT_DEBIT, que el historial distingue")
    void aForfeitedGoalChargesWithItsOwnDebitType() {
        UUID only = contribution("50.00", "20.00");

        charge(CollectiveSettlement.GOAL_FORFEITED, "20.00", only);

        assertAccount(only, "30.00", "0.00");
        assertDebit(only, "-20.00", "COLLECTIVE_FORFEIT_DEBIT");
    }

    @Test
    @DisplayName("si un aporte se libero antes del lote, el chequeo previo no le cobra a nadie")
    void aContributionReleasedBeforeTheBatchChargesNobody() {
        // The release commits before the batch starts, so it is the processor's pre-check that
        // stops it, before any write. The guard of the locked re-read (a hold that changes after
        // that check) is the one confirmHold shares: HoldTransactionServiceImplTest pins it.
        UUID first = contribution("100.00", "30.00");
        UUID second = contribution("100.00", "45.00");
        UUID secondHold = holdOf(second);
        transaction.executeWithoutResult(status ->
                holds.releaseHold(secondHold, HoldReleaseReason.ACCOUNT_DEACTIVATED));

        charge(CollectiveSettlement.GOAL_REACHED, "75.00", first, second);

        assertAccount(first, "100.00", "30.00");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM coins_ledgers WHERE account_id IN (?, ?)",
                Integer.class, first.toString(), second.toString()), "all or nothing: no entry at all");
        assertEquals(0, replies("COLLECTIVE_PURCHASE_CONFIRMED"));
    }

    @Test
    @DisplayName("HU103 T05: un aporte vencido, todavia PENDING, rechaza el lote entero y no cobra a nadie")
    void anExpiredContributionRejectsTheWholeBatch() {
        // The expiration job has not run yet, so the hold is still PENDING: only its expires_at
        // says it is due. The fixture moves it back; the application never edits expires_at so.
        UUID first = contribution("100.00", "30.00");
        UUID second = contribution("100.00", "45.00");
        jdbc.update("UPDATE coin_holds SET expires_at = expires_at - INTERVAL 2 HOUR WHERE id = ?",
                holdOf(second).toString());

        charge(CollectiveSettlement.GOAL_REACHED, "75.00", first, second);

        assertNobodyCharged(first, second);
        assertEquals("HOLD_SET_MISMATCH", rejectionReason());
    }

    @Test
    @DisplayName("una cuenta con el saldo roto cobrada al final revierte a las que ya se habian cobrado")
    void aBrokenBalanceInTheLastChargedAccountRollsBackTheOthers() {
        // The batch charges in account order, so the broken account is the highest id and the
        // other two are already charged when it fails. Its totalBalance below its reserve is a
        // broken invariant (fixture only), so requireWithinTotal stops it before the debit.
        UUID first = contribution("100.00", "30.00");
        UUID second = contribution("100.00", "45.00");
        UUID third = contribution("100.00", "25.00");
        UUID last = Stream.of(first, second, third).max(Comparator.comparing(UUID::toString)).orElseThrow();
        jdbc.update("UPDATE student_accounts SET total_balance = 10.00 WHERE id = ?", last.toString());

        charge(CollectiveSettlement.GOAL_REACHED, "100.00", first, second, third);

        assertEquals("INSUFFICIENT_BALANCE", rejectionReason());
        assertEquals(0, committedHolds(), "every contribution stays PENDING");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM coins_ledgers WHERE account_id IN (?, ?, ?)",
                Integer.class, first.toString(), second.toString(), third.toString()), "no entry at all");
        for (UUID account : List.of(first, second, third)) {
            if (!account.equals(last)) {
                Map<String, Object> row = jdbc.queryForMap("SELECT total_balance FROM student_accounts WHERE id = ?",
                        account.toString());
                assertEquals(0, new BigDecimal("100.00").compareTo((BigDecimal) row.get("total_balance")),
                        "an account charged before the broken one is rolled back");
            }
        }
    }

    @Test
    @DisplayName("Un aporte de una cuenta de otra organización rechaza el lote con ACCOUNT_NOT_FOUND")
    void aContributionOfAnotherOrganizationRejectsTheBatchInsteadOfFailing() {
        UUID first = contribution("100.00", "30.00");
        UUID second = contribution("100.00", "45.00");
        // Fixture only: inside this organization that account reads as missing.
        jdbc.update("UPDATE student_accounts SET organization_id = ? WHERE id = ?",
                UUID.randomUUID().toString(), second.toString());

        charge(CollectiveSettlement.GOAL_REACHED, "75.00", first, second);

        assertEquals("ACCOUNT_NOT_FOUND", rejectionReason());
        assertNobodyCharged(first, second);
    }

    @Test
    @DisplayName("HLD-43: 201 aportes se rechazan sin cobrar el aporte real")
    void aBatchOverTheLimitDoesNotChargeAnExistingContribution() {
        UUID contributor = contribution("100.00", "30.00");
        List<UUID> holdIds = new ArrayList<>();
        holdIds.add(holdOf(contributor));
        for (int index = 1; index <= 200; index++) {
            holdIds.add(UUID.randomUUID());
        }
        String eventId = UUID.randomUUID().toString();
        commandIds.add(eventId);

        processor.process(new CollectiveChargeContext(eventId, "COLLECTIVE_PURCHASE_CONFIRM_REQUESTED", MARKET),
                new CollectiveChargeCommand(goal, course, holdIds, new BigDecimal("30.00"),
                        CollectiveSettlement.GOAL_REACHED));

        assertEquals("BATCH_TOO_LARGE", rejectionReason());
        assertAccount(contributor, "100.00", "30.00");
        assertEquals(0, committedHolds());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?",
                Integer.class, contributor.toString()));
        assertEquals(0, replies("COLLECTIVE_PURCHASE_CONFIRMED"));
    }

    // ---------- helpers ----------

    @Test
    @DisplayName("HU134: el mismo lote con otro event_id despues del cobro recibe la confirmacion original")
    void aChargedGoalAskedAgainWithAnotherEventIdGetsTheOriginalConfirmation() {
        UUID first = contribution("100.00", "30.00");
        UUID second = contribution("100.00", "45.00");
        charge(CollectiveSettlement.GOAL_FORFEITED, "75.00", first, second);

        charge(CollectiveSettlement.GOAL_FORFEITED, "75.00", second, first);

        assertEquals(2, replies("COLLECTIVE_PURCHASE_CONFIRMED"), "one confirmation per command");
        assertEquals(0, replies("COLLECTIVE_PURCHASE_REJECTED"));
        List<String> payloads = jdbc.queryForList("SELECT payload FROM outbox_events WHERE event_type = ? "
                + "AND aggregate_id = ? ORDER BY id", String.class, "COLLECTIVE_PURCHASE_CONFIRMED", goal);
        assertEquals(withoutCorrelation(payloads.get(0)), withoutCorrelation(payloads.get(1)),
                "the data of the first charge, only the correlation_id changes");
        // Nothing charged twice: one debit per account and the balances of the first charge.
        assertDebit(first, "-30.00", "COLLECTIVE_FORFEIT_DEBIT");
        assertDebit(second, "-45.00", "COLLECTIVE_FORFEIT_DEBIT");
        assertAccount(first, "70.00", "0.00");
        assertAccount(second, "55.00", "0.00");
    }

    @Test
    @DisplayName("HU134: el mismo lote con el otro settlement despues del cobro sigue siendo HOLD_SET_MISMATCH")
    void aChargedGoalAskedAgainWithAnotherSettlementIsStillAMismatch() {
        UUID only = contribution("100.00", "30.00");
        charge(CollectiveSettlement.GOAL_REACHED, "30.00", only);

        charge(CollectiveSettlement.GOAL_FORFEITED, "30.00", only);

        assertEquals("HOLD_SET_MISMATCH", rejectionReason());
        assertEquals(1, replies("COLLECTIVE_PURCHASE_CONFIRMED"), "only the first charge confirmed");
        assertDebit(only, "-30.00", "COLLECTIVE_PURCHASE_DEBIT");
    }

    @Test
    @DisplayName("un lote que agoto los reintentos se contesta TECHNICAL_FAILURE y no le cobra a nadie")
    void aBatchOutOfRetriesIsAnsweredAndChargesNobody() {
        UUID first = contribution("100.00", "30.00");
        UUID second = contribution("100.00", "45.00");
        String eventId = UUID.randomUUID().toString();
        commandIds.add(eventId);

        listener.onRetriesExhausted(exhaustedCommand(eventId, "75.00", first, second));

        assertEquals("TECHNICAL_FAILURE", rejectionReason());
        assertNobodyCharged(first, second);
    }

    // The last attempt failed, but an earlier one had committed: the goal is charged, and a
    // rejection would tell Market the opposite. The saved confirmation is answered instead.
    @Test
    @DisplayName("un lote ya cobrado que agota los reintentos reenvia la confirmacion, no un rechazo")
    void aChargedBatchOutOfRetriesResendsItsConfirmation() {
        UUID only = contribution("100.00", "30.00");
        String holdIdsSource = holdOf(only).toString();
        String eventId = charge(CollectiveSettlement.GOAL_REACHED, "30.00", only);

        listener.onRetriesExhausted(exhaustedCommand(eventId, "30.00", holdIdsSource));

        assertEquals(0, replies("COLLECTIVE_PURCHASE_REJECTED"));
        assertEquals(1, replies("COLLECTIVE_PURCHASE_CONFIRMED"), "resent with its own event_id");
        assertDebit(only, "-30.00", "COLLECTIVE_PURCHASE_DEBIT");
    }

    private EventEnvelope exhaustedCommand(String eventId, String total, UUID... accountIds) {
        return exhaustedCommand(eventId, total, Stream.of(accountIds).map(this::holdOf).map(UUID::toString)
                .toArray(String[]::new));
    }

    private EventEnvelope exhaustedCommand(String eventId, String total, String... holdIds) {
        String listed = Stream.of(holdIds).map(id -> "\"" + id + "\"").collect(Collectors.joining(","));
        return EventEnvelope.builder()
                .eventId(eventId)
                .eventType("COLLECTIVE_PURCHASE_CONFIRM_REQUESTED")
                .eventVersion(EventEnvelope.EVENT_VERSION)
                .producer(MARKET)
                .payload("{\"order_id\":\"%s\",\"course_id\":\"%s\",\"expected_hold_ids\":[%s],"
                        .formatted(goal, course, listed)
                        + "\"expected_total_amount\":%s,\"settlement\":\"GOAL_REACHED\"}".formatted(total))
                .build();
    }

    private static String withoutCorrelation(String payload) {
        return payload.replaceAll("\"correlation_id\"\\s*:\\s*\"[^\"]*\"\\s*,?", "");
    }

    private void assertNobodyCharged(UUID first, UUID second) {
        assertAccount(first, "100.00", "30.00");
        assertAccount(second, "100.00", "45.00");
        assertEquals(0, committedHolds(), "every contribution stays PENDING");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM coins_ledgers WHERE account_id IN (?, ?)",
                Integer.class, first.toString(), second.toString()), "all or nothing: no entry at all");
        assertEquals(0, replies("COLLECTIVE_PURCHASE_CONFIRMED"));
    }

    /** The reason of the single rejection of the batch, read from its outbox row. */
    private String rejectionReason() {
        assertEquals(1, replies("COLLECTIVE_PURCHASE_REJECTED"), "one rejection for the whole batch");
        String payload = jdbc.queryForObject("SELECT payload FROM outbox_events WHERE event_type = ? "
                + "AND aggregate_id = ?", String.class, "COLLECTIVE_PURCHASE_REJECTED", goal);
        Matcher reason = Pattern.compile("\"reason\"\\s*:\\s*\"([A-Z_]+)\"")
                .matcher(payload);
        return reason.find() ? reason.group(1) : payload;
    }

    /** Opens an account with a balance and gives it one PENDING contribution to the goal. */
    private UUID contribution(String balance, String amount) {
        String student = UUID.randomUUID().toString();
        UUID accountId = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(student, course),
                    UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalBalance(new BigDecimal(balance));
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        createdAccounts.add(accountId);
        transaction.executeWithoutResult(status -> holds.createHold(student, course, goal,
                HoldOrderType.COLLECTIVE_PURCHASE, new BigDecimal(amount), GOAL_TTL_SECONDS));
        return accountId;
    }

    private String charge(CollectiveSettlement settlement, String total, UUID... accountIds) {
        List<UUID> holdIds = new ArrayList<>();
        for (UUID account : accountIds) {
            holdIds.add(holdOf(account));
        }
        String eventId = UUID.randomUUID().toString();
        commandIds.add(eventId);
        processor.process(new CollectiveChargeContext(eventId, "COLLECTIVE_PURCHASE_CONFIRM_REQUESTED", MARKET),
                new CollectiveChargeCommand(goal, course, holdIds, new BigDecimal(total), settlement));
        return eventId;
    }

    private UUID holdOf(UUID accountId) {
        return UUID.fromString(jdbc.queryForObject("SELECT id FROM coin_holds WHERE account_id = ?",
                String.class, accountId.toString()));
    }

    private void assertAccount(UUID accountId, String total, String reserved) {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT total_balance, reserved_balance FROM student_accounts WHERE id = ?", accountId.toString());
        assertEquals(0, new BigDecimal(total).compareTo((BigDecimal) row.get("total_balance")), "total");
        assertEquals(0, new BigDecimal(reserved).compareTo((BigDecimal) row.get("reserved_balance")), "reserved");
    }

    private void assertDebit(UUID accountId, String amount, String movementType) {
        Map<String, Object> entry = jdbc.queryForMap("SELECT amount, movement_type, source_reference_id "
                + "FROM coins_ledgers WHERE account_id = ?", accountId.toString());
        assertEquals(0, new BigDecimal(amount).compareTo((BigDecimal) entry.get("amount")), "amount");
        assertEquals(movementType, entry.get("movement_type"));
        assertEquals(goal, entry.get("source_reference_id"), "the entry points at the goal");
    }

    private int committedHolds() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM coin_holds WHERE order_id = ? AND status = 'COMMITTED'",
                Integer.class, goal);
    }

    private int replies(String eventType) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE event_type = ? AND aggregate_id = ?",
                Integer.class, eventType, goal);
    }
}
