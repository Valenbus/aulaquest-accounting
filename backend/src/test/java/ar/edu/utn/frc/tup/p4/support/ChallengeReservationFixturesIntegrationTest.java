package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationResponse;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.InsufficientLivesException;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemEquipRequestedHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Documents and verifies {@link ChallengeReservationFixtures} against real MySQL 8: every
 * other domain's integration test that needs a challenge already started should be able to
 * copy this usage as-is. Runs the real {@code ChallengeReservationService} over the real
 * life-hold and inventory writers — nothing here is a test double.
 */
@TestPropertySource(properties = {
        "app.lifeholds.enabled=true",
        "app.lives.writer.enabled=true",
        "app.inventory.writer.enabled=true",
        "app.challenges.reservations.enabled=true"
})
class ChallengeReservationFixturesIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    @Autowired
    private ChallengeReservationService reservations;
    @Autowired
    private ItemConfirmedHandler itemConfirmed;
    @Autowired
    private ItemEquipRequestedHandler itemEquip;

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        // The equip event of the inventory fixture carries the account id as its aggregate.
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id = ?", id);
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM life_holds WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM inventory_items WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM life_holds WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_items WHERE account_id = ?", id);
    }

    @Test
    void reservePersistsAPendingHoldAndReservesOneLife() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> entityOf(acc).setCurrentLives(3));
        String challenge = UUID.randomUUID().toString();

        ChallengeReservationResponse response = ChallengeReservationFixtures.reserve(reservations, account,
                challenge);

        assertThat(response.challengeId()).isEqualTo(challenge);
        assertThat(response.studentId()).isEqualTo(account.key().studentId());
        assertThat(response.reservedItems()).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM life_holds WHERE id = ?", String.class,
                response.lifeHoldId())).isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject("SELECT reserved_lives FROM student_accounts WHERE id = ?",
                Integer.class, account.accountId().toString())).isEqualTo(1);
    }

    @Test
    void reserveAlsoReservesTheEquippedItemThatApplies() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> entityOf(acc).setCurrentLives(3));
        UUID item = InventoryItemFixtures.buyAndEquipItem(itemConfirmed, itemEquip, jdbcTemplate, account,
                this::trackEvent);
        String challenge = UUID.randomUUID().toString();

        ChallengeReservationResponse response = ChallengeReservationFixtures.reserve(reservations, account,
                challenge);

        assertThat(response.reservedItems()).hasSize(1);
        assertThat(response.reservedItems().get(0).itemInstanceId()).isEqualTo(item);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class,
                item.toString())).isEqualTo("RESERVED");
        assertThat(jdbcTemplate.queryForObject("SELECT reserved_challenge_id FROM inventory_items WHERE id = ?",
                String.class, item.toString())).isEqualTo(challenge);
    }

    @Test
    void reservingTheSameChallengeAgainReturnsTheExistingHold() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> entityOf(acc).setCurrentLives(3));
        String challenge = UUID.randomUUID().toString();

        ChallengeReservationResponse first = ChallengeReservationFixtures.reserve(reservations, account, challenge);
        ChallengeReservationResponse retry = ChallengeReservationFixtures.reserve(reservations, account, challenge,
                ChallengeReservationFixtures.PRACTICAL, true);

        assertThat(retry.lifeHoldId()).isEqualTo(first.lifeHoldId());
        assertThat(jdbcTemplate.queryForObject("SELECT reserved_lives FROM student_accounts WHERE id = ?",
                Integer.class, account.accountId().toString())).isEqualTo(1);
    }

    @Test
    void reserveWithoutALifeAtStakeCreatesNoHoldAndReservesTheEquippedItem() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> entityOf(acc).setCurrentLives(3));
        UUID item = InventoryItemFixtures.buyAndEquipItem(itemConfirmed, itemEquip, jdbcTemplate, account,
                this::trackEvent);
        String challenge = UUID.randomUUID().toString();

        ChallengeReservationResponse response = ChallengeReservationFixtures.reserve(reservations, account,
                challenge, ChallengeReservationFixtures.PRACTICAL, false);

        assertThat(response.lifeHoldId()).isNull();
        assertThat(response.reservedItems()).hasSize(1);
        assertThat(response.reservedItems().get(0).itemInstanceId()).isEqualTo(item);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM life_holds WHERE account_id = ?",
                Integer.class, account.accountId().toString())).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT reserved_lives FROM student_accounts WHERE id = ?",
                Integer.class, account.accountId().toString())).isZero();
    }

    @Test
    void reservingAgainWithoutALifeAtStakeReturnsTheSameItems() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> entityOf(acc).setCurrentLives(3));
        UUID item = InventoryItemFixtures.buyAndEquipItem(itemConfirmed, itemEquip, jdbcTemplate, account,
                this::trackEvent);
        String challenge = UUID.randomUUID().toString();

        ChallengeReservationFixtures.reserve(reservations, account, challenge,
                ChallengeReservationFixtures.PRACTICAL, false);
        ChallengeReservationResponse retry = ChallengeReservationFixtures.reserve(reservations, account, challenge,
                ChallengeReservationFixtures.PRACTICAL, false);

        assertThat(retry.lifeHoldId()).isNull();
        assertThat(retry.reservedItems()).hasSize(1);
        assertThat(retry.reservedItems().get(0).itemInstanceId()).isEqualTo(item);
    }

    @Test
    void reservePropagatesInsufficientLivesForAnAccountWithoutLives() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> entityOf(acc).setCurrentLives(0));

        assertThatExceptionOfType(InsufficientLivesException.class).isThrownBy(() ->
                ChallengeReservationFixtures.reserve(reservations, account, UUID.randomUUID().toString()));
    }
}
