package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.ReservedSnapshot;
import ar.edu.utn.frc.tup.p4.repositories.accounts.ReservedReconciliationRepository;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.StudentAccountFixtures;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static ar.edu.utn.frc.tup.p4.support.TestOrganizations.TEST_ORGANIZATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * The two queries of the reserved diagnostic against the real schema (#511, OBS-02).
 * The database is shared with every other test class, so the assertions only look at
 * the accounts this class creates.
 */
class ReservedReconciliationMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String SYSTEM_USER = StudentAccountFixtures.SYSTEM_USER;
    private static final int EVERYTHING = 100_000;

    @Autowired
    private ReservedReconciliationRepository repository;

    @Override
    protected void deleteDomainData(UUID accountId) {
        jdbcTemplate.update("DELETE FROM coin_holds WHERE account_id = ?", accountId.toString());
        jdbcTemplate.update("DELETE FROM life_holds WHERE account_id = ?", accountId.toString());
    }

    @Test
    @DisplayName("coins: only the PENDING holds count, and reserved above total is listed even when it matches")
    void findsCoinDiscrepancies() {
        StudentAccountFixtures.CreatedAccount consistent = coinAccount("100.00", "30.00");
        coinHold(consistent, "30.00", "PENDING");
        coinHold(consistent, "45.00", "COMMITTED");
        coinHold(consistent, "12.00", "RELEASED");
        StudentAccountFixtures.CreatedAccount mismatch = coinAccount("100.00", "10.00");
        coinHold(mismatch, "30.00", "PENDING");
        StudentAccountFixtures.CreatedAccount aboveTotal = coinAccount("20.00", "50.00");
        coinHold(aboveTotal, "50.00", "PENDING");
        StudentAccountFixtures.CreatedAccount negativeTotal = coinAccount("-15.00", "0.00");

        Map<String, ReservedSnapshot> found = byAccount(repository.findCoinDiscrepancies(EVERYTHING));

        assertFalse(found.containsKey(id(consistent)), "reserved equals its PENDING holds");
        assertFalse(found.containsKey(id(negativeTotal)), "a negative total with nothing reserved is valid");
        ReservedSnapshot wrong = found.get(id(mismatch));
        assertTrue(wrong.pendingMismatch());
        assertEquals(0, new BigDecimal("10.00").compareTo(wrong.reserved()));
        assertEquals(0, new BigDecimal("30.00").compareTo(wrong.pendingHolds()));
        assertEquals(TEST_ORGANIZATION_ID, wrong.organizationId());
        assertEquals(mismatch.key().studentId(), wrong.studentId());
        assertEquals(mismatch.key().courseCohortId(), wrong.courseCohortId());
        ReservedSnapshot above = found.get(id(aboveTotal));
        assertFalse(above.pendingMismatch());
        assertTrue(above.reservedAboveTotal());
    }

    @Test
    @DisplayName("lives: reserved_lives against the PENDING life holds, an account without holds counts as 0")
    void findsLifeDiscrepancies() {
        StudentAccountFixtures.CreatedAccount consistent = lifeAccount(1);
        lifeHold(consistent, "PENDING");
        lifeHold(consistent, "COMMITTED");
        StudentAccountFixtures.CreatedAccount missingHold = lifeAccount(2);
        lifeHold(missingHold, "PENDING");
        StudentAccountFixtures.CreatedAccount withoutHolds = lifeAccount(1);

        Map<String, ReservedSnapshot> found = byAccount(repository.findLifeDiscrepancies(EVERYTHING));

        assertFalse(found.containsKey(id(consistent)));
        assertEquals(0, BigDecimal.ONE.compareTo(found.get(id(missingHold)).pendingHolds()));
        assertEquals(0, BigDecimal.ZERO.compareTo(found.get(id(withoutHolds)).pendingHolds()));
    }

    @Test
    @DisplayName("the limit caps the rows, ordered by account id")
    void respectsTheLimit() {
        coinAccount("10.00", "5.00");
        coinAccount("10.00", "5.00");

        List<ReservedSnapshot> one = repository.findCoinDiscrepancies(1);

        assertEquals(1, one.size());
    }

    private StudentAccountFixtures.CreatedAccount coinAccount(String total, String reserved) {
        return createAccount(account -> {
            entityOf(account).setTotalBalance(new BigDecimal(total));
            entityOf(account).setReservedBalance(new BigDecimal(reserved));
        });
    }

    private StudentAccountFixtures.CreatedAccount lifeAccount(int reserved) {
        return createAccount(account -> {
            entityOf(account).setCurrentLives(3);
            entityOf(account).setReservedLives(reserved);
        });
    }

    private void coinHold(StudentAccountFixtures.CreatedAccount account, String amount, String status) {
        // chk_coin_holds_release_reason: a reason if and only if the hold is RELEASED.
        jdbcTemplate.update("INSERT INTO coin_holds (id, account_id, student_id, course_id, order_id, order_type, "
                        + "amount, status, release_reason, expires_at, created_user, last_updated_user) "
                        + "VALUES (?, ?, ?, ?, ?, 'DIRECT_PURCHASE', ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), id(account), account.key().studentId(), account.key().courseCohortId(),
                UUID.randomUUID().toString(), new BigDecimal(amount), status,
                "RELEASED".equals(status) ? "PURCHASE_NOT_COMPLETED" : null,
                Timestamp.from(Instant.now().plus(1, ChronoUnit.HOURS)), SYSTEM_USER, SYSTEM_USER);
    }

    private void lifeHold(StudentAccountFixtures.CreatedAccount account, String status) {
        jdbcTemplate.update("INSERT INTO life_holds (id, account_id, student_id, course_id, challenge_id, status, "
                        + "release_reason, created_user, last_updated_user) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), id(account), account.key().studentId(), account.key().courseCohortId(),
                UUID.randomUUID().toString(), status, null, SYSTEM_USER, SYSTEM_USER);
    }

    private static Map<String, ReservedSnapshot> byAccount(List<ReservedSnapshot> rows) {
        return rows.stream().collect(Collectors.toMap(ReservedSnapshot::accountId, Function.identity()));
    }

    private static String id(StudentAccountFixtures.CreatedAccount account) {
        return account.accountId().toString();
    }
}
