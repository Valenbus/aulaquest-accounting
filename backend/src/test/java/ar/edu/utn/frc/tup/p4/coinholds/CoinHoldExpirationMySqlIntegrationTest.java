package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldExpirationScheduler;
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
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * TTL expiration of coin holds against real MySQL 8, with Market's hold commands turned
 * off: the job has to work without app.holds.commands.enabled. The scheduler is off in
 * tests, so each run is triggered by hand.
 * The MySQL container is shared: each test deletes the rows it created, and only asserts
 * on its own account, since the job may also release expired holds of other classes.
 * DELETE is fixture-only: the application never deletes holds nor accounts.
 */
@TestPropertySource(properties = {
        "app.holds.commands.enabled=false",
        "app.holds.expiration.enabled=true"
})
class CoinHoldExpirationMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";

    @Autowired
    private CoinHoldExpirationScheduler job;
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
    void openAccount() {
        student = UUID.randomUUID().toString();
        course = UUID.randomUUID().toString();
        accountId = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(student, course),
                    UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalBalance(new BigDecimal("1000.00"));
            accounts.saveLocked(account);
            return account.getAccountId();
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
    void anExpiredHoldIsReleasedWithHoldExpiredAndTheOtherStaysPending() throws Exception {
        Instant expiresAt = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
        UUID expired = insertPending(HoldOrderType.AUCTION_BID, "250.50", expiresAt);
        UUID alive = insertPending(HoldOrderType.DIRECT_PURCHASE, "100.00", Instant.now().plusSeconds(300));

        job.expireDueHolds();

        assertEquals("RELEASED", holdColumn(expired, "status"));
        assertEquals("TTL_EXPIRED", holdColumn(expired, "release_reason"));
        assertEquals("PENDING", holdColumn(alive, "status"));
        assertEquals(0, new BigDecimal("100.00").compareTo(balance("reserved_balance")));
        assertEquals(0, new BigDecimal("1000.00").compareTo(balance("total_balance")));
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?"));
        assertEquals(List.of("HOLD_EXPIRED"), eventTypesOf(expired));
        assertEquals(List.of(), eventTypesOf(alive));
        JsonNode payload = mapper.readTree(jdbc.queryForObject("SELECT payload FROM outbox_events WHERE"
                + " aggregate_type = 'COIN_HOLD' AND aggregate_id = ?", String.class, expired.toString()));
        assertFalse(payload.has("correlation_id"));
        assertEquals("TTL_EXPIRED", payload.get("release_reason").asText());
        assertEquals(expiresAt, Instant.parse(payload.get("expires_at").asText()));
        assertTrue(Instant.parse(payload.get("expired_at").asText()).isAfter(expiresAt));
        assertEquals(student + ":" + course, jdbc.queryForObject("SELECT partition_key FROM outbox_events"
                + " WHERE aggregate_type = 'COIN_HOLD' AND aggregate_id = ?", String.class, expired.toString()));
    }

    // entity_version (Meli, PR #31) against real MySQL: the release bumps it, and the
    // audit triggers recreated by V20261017002106 copy it into every mirror row.
    @Test
    void theReleaseBumpsEntityVersionAndTheAuditMirrorKeepsEachValue() {
        UUID expired = insertPending(HoldOrderType.DIRECT_PURCHASE, "100.00", Instant.now().minusSeconds(60));

        job.expireDueHolds();

        assertEquals("1", holdColumn(expired, "entity_version"));
        assertEquals(List.of(0L, 1L), jdbc.queryForList("SELECT entity_version FROM coin_holds_audit"
                + " WHERE id = ? ORDER BY version", Long.class, expired.toString()));
    }

    @Test
    void aSecondRunFindsNothingLeftToExpire() {
        UUID expired = insertPending(HoldOrderType.DIRECT_PURCHASE, "100.00", Instant.now().minusSeconds(60));

        job.expireDueHolds();
        job.expireDueHolds();

        assertEquals(List.of("HOLD_EXPIRED"), eventTypesOf(expired));
        assertEquals(0, balance("reserved_balance").signum());
    }

    private UUID insertPending(HoldOrderType type, String amount, Instant expiresAt) {
        return transaction.execute(status -> {
            StudentAccount locked = accounts.lockById(accountId);
            CoinHoldEntity hold = CoinHoldEntity.create(new HoldOwner(accountId, student, course),
                    new HoldOrder(UUID.randomUUID().toString(), type, new BigDecimal(amount)),
                    expiresAt, SystemActor.systemUserId());
            holds.insert(hold);
            entityOf(locked).setReservedBalance(locked.getReservedBalance().add(hold.getAmount()));
            accounts.saveLocked(locked);
            return hold.getId();
        });
    }

    private String holdColumn(UUID holdId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM coin_holds WHERE id = ?", String.class,
                holdId.toString());
    }

    private List<String> eventTypesOf(UUID holdId) {
        return jdbc.queryForList("SELECT event_type FROM outbox_events WHERE aggregate_type = 'COIN_HOLD'"
                + " AND aggregate_id = ? ORDER BY id", String.class, holdId.toString());
    }

    private BigDecimal balance(String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM student_accounts WHERE id = ?",
                BigDecimal.class, accountId.toString());
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class, accountId.toString());
        return value == null ? 0 : value;
    }
}
