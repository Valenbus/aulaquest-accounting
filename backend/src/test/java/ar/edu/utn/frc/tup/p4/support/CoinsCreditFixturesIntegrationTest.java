package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidChallengeCreditAmountException;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Documents and verifies {@link CoinsCreditFixtures} against real MySQL 8: every
 * other domain's integration test that needs an existing coins credit should be
 * able to copy this usage as-is. Runs person 2's real {@code CoinsCreditService},
 * wired to its real production adapters over person 1 and person 8 — nothing here
 * is a test double.
 */
@TestPropertySource(properties = "app.coins.writer.enabled=true")
class CoinsCreditFixturesIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String CHALLENGE_ID = "chl-fixture-1";

    @Autowired
    private CoinsCreditService coinsCredit;

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id = ?", id);
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM coins_ledgers WHERE account_id = ?", id);
    }

    @Test
    void creditChallengeCoinsPersistsTheEntryAndUpdatesTheBalance() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });

        CoinsLedgerEntryEntity entry = transactionTemplate.execute(status -> CoinsCreditFixtures.creditChallengeCoins(
                coinsCredit, account.accountId(), CHALLENGE_ID, new BigDecimal("50.00")));

        assertThat(entry.getMovementType().name()).isEqualTo("CHALLENGE_CREDIT");
        assertThat(entry.getAmount()).isEqualByComparingTo("50.00");
        assertThat(totalBalance(account.accountId())).isEqualByComparingTo("50.00");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?",
                Integer.class, account.accountId().toString())).isEqualTo(1);
    }

    @Test
    void creditChallengeCoinsWithAnExplicitEventIdStillAttributesTheCreditToTheChallenge() {
        // The eventId is only logged in production, so what is observable here is that the
        // explicit-eventId overload persists the entry under the same challenge reference.
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        String eventId = UUID.randomUUID().toString();

        CoinsLedgerEntryEntity entry = transactionTemplate.execute(status -> CoinsCreditFixtures.creditChallengeCoins(
                coinsCredit, eventId, account.accountId(), CHALLENGE_ID, new BigDecimal("10.00")));

        assertThat(entry.getSourceReferenceId()).isEqualTo(CHALLENGE_ID);
    }

    @Test
    void creditChallengeCoinsPropagatesAnInvalidAmount() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });

        assertThatExceptionOfType(InvalidChallengeCreditAmountException.class).isThrownBy(() ->
                transactionTemplate.execute(status -> CoinsCreditFixtures.creditChallengeCoins(coinsCredit,
                        account.accountId(), CHALLENGE_ID, BigDecimal.ZERO)));
    }

    private BigDecimal totalBalance(UUID accountId) {
        return jdbcTemplate.queryForObject("SELECT total_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, accountId.toString());
    }
}
