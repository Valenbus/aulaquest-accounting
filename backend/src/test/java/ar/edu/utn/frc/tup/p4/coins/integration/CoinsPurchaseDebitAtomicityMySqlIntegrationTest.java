package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Atomicity of the purchase debit against real MySQL 8. The outbox write of
 * BALANCE_DEBITED fails inside confirmHold and nothing may remain: balances,
 * hold, ledger and outbox. Apart from the other purchase tests because the
 * spy on the outbox port needs its own Spring context.
 */
// The flags are explicit: the test application.properties replaces the main
// one on the classpath, so the defaults of src/main do not apply to tests.
// The spy also gives this class its own Spring context.
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.coins.writer.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300"
})
class CoinsPurchaseDebitAtomicityMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    @MockitoSpyBean
    private OutboxEventPort outbox;
    @Autowired
    private HoldTransactionService holds;
    @Autowired
    private CoinsCreditService creditService;

    private String student;
    private String course;
    private UUID accountId;

    @AfterEach
    void deleteHoldData() {
        if (accountId == null) {
            return;
        }
        // Runs before the base cleanup, which deletes the account.
        jdbcTemplate.update("DELETE FROM outbox_events WHERE partition_key = ?", student + ":" + course);
        jdbcTemplate.update("DELETE FROM coin_holds WHERE account_id = ?", accountId.toString());
    }

    @Test
    @DisplayName("si falla el outbox al confirmar una compra no queda nada, y el reintento la completa")
    void failedOutboxWriteLeavesNoTraceOfThePurchase() {
        student = UUID.randomUUID().toString();
        course = UUID.randomUUID().toString();
        accountId = createAccount(student, course);
        String creditEvent = trackEvent(UUID.randomUUID().toString());
        transactionTemplate.executeWithoutResult(status -> creditService.applyChallengeCredit(
                creditEvent, accountId, UUID.randomUUID().toString(), new BigDecimal("1000.00")));
        UUID holdId = transactionTemplate.execute(status -> holds.createHold(student, course,
                UUID.randomUUID().toString(), HoldOrderType.DIRECT_PURCHASE, new BigDecimal("100.00"), null)
                .getId());
        State before = state(holdId);
        // The credit also went through the port: only the confirm may count.
        clearInvocations(outbox);
        // OutboxEventWriter is MANDATORY and the spy sits behind its transactional proxy, so even
        // stubbing and verifying it go through a transaction.
        transactionTemplate.executeWithoutResult(status -> doThrow(
                new DataAccessResourceFailureException("outbox unavailable")).when(outbox).append(any()));

        assertThrows(DataAccessResourceFailureException.class,
                () -> transactionTemplate.executeWithoutResult(status -> holds.confirmHold(holdId)));

        ArgumentCaptor<OutboxMessage> sent = ArgumentCaptor.forClass(OutboxMessage.class);
        transactionTemplate.executeWithoutResult(status -> verify(outbox, times(1)).append(sent.capture()));
        assertEquals("BALANCE_DEBITED", sent.getValue().getEventType());
        State after = state(holdId);
        assertAll(
                () -> assertEquals(before, after),
                () -> assertEquals(0, new BigDecimal("1000.00").compareTo(after.total())),
                () -> assertEquals(0, new BigDecimal("100.00").compareTo(after.reserved())),
                () -> assertEquals("PENDING", after.holdStatus()),
                () -> assertEquals(1, after.ledgerRows()),
                () -> assertEquals(1, after.outboxRows()));

        // The hold was not left half done: the same confirm works once the outbox is back.
        transactionTemplate.executeWithoutResult(status -> doCallRealMethod().when(outbox).append(any()));
        transactionTemplate.executeWithoutResult(status -> holds.confirmHold(holdId));
        State retried = state(holdId);
        assertAll(
                () -> assertEquals(0, new BigDecimal("900.00").compareTo(retried.total())),
                () -> assertEquals(0, BigDecimal.ZERO.compareTo(retried.reserved())),
                () -> assertEquals("COMMITTED", retried.holdStatus()),
                () -> assertEquals(2, retried.ledgerRows()),
                () -> assertEquals(2, retried.outboxRows()));
    }

    private State state(UUID holdId) {
        BigDecimal total = jdbcTemplate.queryForObject("SELECT total_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, accountId.toString());
        BigDecimal reserved = jdbcTemplate.queryForObject(
                "SELECT reserved_balance FROM student_accounts WHERE id = ?", BigDecimal.class,
                accountId.toString());
        String status = jdbcTemplate.queryForObject("SELECT status FROM coin_holds WHERE id = ?", String.class,
                holdId.toString());
        Integer events = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE partition_key = ?",
                Integer.class, student + ":" + course);
        return new State(total, reserved, status, ledgerRows(accountId), events == null ? 0 : events);
    }

    /** What the purchase may touch, read straight from the tables. */
    private record State(BigDecimal total, BigDecimal reserved, String holdStatus, int ledgerRows,
                         int outboxRows) {
    }
}
