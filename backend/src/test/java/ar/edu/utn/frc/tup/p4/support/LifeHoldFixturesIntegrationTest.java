package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.InsufficientLivesException;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Documents and verifies {@link LifeHoldFixtures} against real MySQL 8: every other
 * domain's integration test that needs an already-reserved life should be able to
 * copy this usage as-is. Runs person 6's real {@code LifeHoldTransactionService} over
 * the real persistence and the real inventory writer that the service needs wired —
 * nothing here is a test double. The flags are the same as in
 * {@code ChallengeReservationFixturesIntegrationTest} on purpose, so both share one
 * Spring context.
 */
@TestPropertySource(properties = {
        "app.lifeholds.enabled=true",
        "app.lives.writer.enabled=true",
        "app.inventory.writer.enabled=true",
        "app.challenges.reservations.enabled=true"
})
class LifeHoldFixturesIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String CHALLENGE_ID = "chl-fixture-1";

    @Autowired
    private LifeHoldTransactionService lifeHolds;

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM life_holds WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM life_holds WHERE account_id = ?", id);
    }

    @Test
    void openHoldPersistsAPendingHoldAndReservesOneLife() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> entityOf(acc).setCurrentLives(3));

        LifeHoldEntity hold = transactionTemplate.execute(status ->
                LifeHoldFixtures.openHold(lifeHolds, accountAccess, account.accountId(), CHALLENGE_ID));

        assertThat(hold.getStatus()).isEqualTo(LifeHoldStatus.PENDING);
        assertThat(hold.getAccountId()).isEqualTo(account.accountId());
        assertThat(reservedLives(account.accountId())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM life_holds WHERE id = ?", String.class,
                hold.getId().toString())).isEqualTo("PENDING");
    }

    @Test
    void openHoldPropagatesInsufficientLivesForAnAccountWithoutLives() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> entityOf(acc).setCurrentLives(0));

        assertThatExceptionOfType(InsufficientLivesException.class).isThrownBy(() ->
                transactionTemplate.execute(status ->
                        LifeHoldFixtures.openHold(lifeHolds, accountAccess, account.accountId(), CHALLENGE_ID)));
    }

    private int reservedLives(UUID accountId) {
        return jdbcTemplate.queryForObject("SELECT reserved_lives FROM student_accounts WHERE id = ?",
                Integer.class, accountId.toString());
    }
}
