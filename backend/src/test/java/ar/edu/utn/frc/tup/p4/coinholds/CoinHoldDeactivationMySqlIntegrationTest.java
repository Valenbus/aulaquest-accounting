package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountCoinReservationsPort;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Coin-hold release on account deactivation against real MySQL 8, with Market's
 * hold commands turned off: the port has to exist without app.holds.commands.enabled.
 * The MySQL container is shared: each test deletes the rows it created.
 * DELETE is fixture-only: the application never deletes holds nor accounts.
 */
@TestPropertySource(properties = "app.holds.commands.enabled=false")
class CoinHoldDeactivationMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";

    @Autowired
    private AccountCoinReservationsPort deactivation;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private CoinHoldRepository holds;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper mapper;

    private String student;
    private String course;
    private UUID accountId;

    @BeforeEach
    void openAccountWithTwoPendingHolds() {
        student = UUID.randomUUID().toString();
        course = UUID.randomUUID().toString();
        accountId = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(student, course),
                    UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalBalance(new BigDecimal("1000.00"));
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        transaction.executeWithoutResult(status -> {
            StudentAccount locked = accounts.lockById(accountId);
            insertPending(locked, HoldOrderType.DIRECT_PURCHASE, "100.00");
            insertPending(locked, HoldOrderType.AUCTION_BID, "250.50");
            accounts.saveLocked(locked);
        });
    }

    @AfterEach
    void deleteCreatedData() {
        jdbc.update("DELETE FROM outbox_events WHERE aggregate_type = 'COIN_HOLD' AND aggregate_id IN"
                + " (SELECT id FROM coin_holds WHERE account_id = ?)", accountId.toString());
        jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM student_accounts WHERE id = ?", accountId.toString());
    }

    @Test
    void deactivationReleasesEveryPendingHoldAndWritesOneEventEach() throws Exception {
        transaction.executeWithoutResult(status -> {
            StudentAccount locked = accounts.lockById(accountId);
            deactivation.releaseForDeactivation(locked, AccountDeactivationContext.archived());
            accounts.saveLocked(locked);
        });

        assertEquals(0, reservedBalance().signum());
        assertEquals(0, new BigDecimal("1000.00").compareTo(totalBalance()));
        assertEquals(2, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?"
                + " AND status = 'RELEASED' AND release_reason = 'ACCOUNT_DEACTIVATED'"));
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?"));
        List<String> payloads = jdbc.queryForList("SELECT payload FROM outbox_events WHERE aggregate_type ="
                + " 'COIN_HOLD' AND event_type = 'HOLD_RELEASED' AND aggregate_id IN"
                + " (SELECT id FROM coin_holds WHERE account_id = ?)", String.class, accountId.toString());
        assertEquals(2, payloads.size());
        JsonNode payload = mapper.readTree(payloads.get(0));
        assertTrue(payload.get("correlation_id").isNull());
        assertEquals("ACCOUNT_DEACTIVATED", payload.get("release_reason").asText());
        assertEquals(List.of(student + ":" + course), jdbc.queryForList("SELECT DISTINCT partition_key"
                + " FROM outbox_events WHERE aggregate_type = 'COIN_HOLD' AND aggregate_id IN"
                + " (SELECT id FROM coin_holds WHERE account_id = ?)", String.class, accountId.toString()));
    }

    @Test
    void releaseRollsBackWithTheCallerTransaction() {
        transaction.executeWithoutResult(status -> {
            StudentAccount locked = accounts.lockById(accountId);
            deactivation.releaseForDeactivation(locked, AccountDeactivationContext.archived());
            accounts.saveLocked(locked);
            status.setRollbackOnly();
        });

        assertEquals(0, new BigDecimal("350.50").compareTo(reservedBalance()));
        assertEquals(2, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ? AND status = 'PENDING'"));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_type = 'COIN_HOLD'"
                + " AND aggregate_id IN (SELECT id FROM coin_holds WHERE account_id = ?)"));
    }

    private void insertPending(StudentAccount locked, HoldOrderType type, String amount) {
        CoinHoldEntity hold = CoinHoldEntity.create(new HoldOwner(accountId, student, course),
                new HoldOrder(UUID.randomUUID().toString(), type, new BigDecimal(amount)),
                Instant.now().plusSeconds(300), SystemActor.systemUserId());
        holds.insert(hold);
        entityOf(locked).setReservedBalance(locked.getReservedBalance().add(hold.getAmount()));
    }

    private BigDecimal reservedBalance() {
        return jdbc.queryForObject("SELECT reserved_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, accountId.toString());
    }

    private BigDecimal totalBalance() {
        return jdbc.queryForObject("SELECT total_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, accountId.toString());
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class, accountId.toString());
        return value == null ? 0 : value;
    }
}
