package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.ItemNotAvailableException;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemEquipRequestedHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Documents and verifies {@link InventoryItemFixtures} against real MySQL 8: every other
 * domain's integration test that needs an item in a known state should be able to copy this
 * usage as-is. Runs person 5's real inventory over the real persistence, with the account built
 * by {@link StudentAccountFixtures} — nothing here is a test double. The first two tests use the
 * message route (the purchase and equip handlers), the rest the service route (see the fixture's
 * class comment). The flags are the same as in {@code ChallengeReservationFixturesIntegrationTest}
 * on purpose, so both share one Spring context.
 */
@TestPropertySource(properties = {
        "app.lifeholds.enabled=true",
        "app.lives.writer.enabled=true",
        "app.inventory.writer.enabled=true",
        "app.challenges.reservations.enabled=true"
})
class InventoryItemFixturesIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String CHALLENGE_ID = "chl-fixture-1";

    @Autowired
    private ItemConfirmedHandler itemConfirmed;
    @Autowired
    private ItemEquipRequestedHandler itemEquip;
    @Autowired
    private InventoryItemService items;
    @Autowired
    private InventoryItemTransactionService equipment;

    @Override
    protected void deleteDomainData(UUID accountId) {
        InventoryItemFixtures.deleteItemsOf(jdbcTemplate, accountId);
    }

    @Test
    void buyAndEquipItemLeavesOneEquippedItemOfTheAccount() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });

        UUID item = InventoryItemFixtures.buyAndEquipItem(itemConfirmed, itemEquip, jdbcTemplate, account,
                this::trackEvent);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_items WHERE account_id = ?",
                Integer.class, account.accountId().toString())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT account_id FROM inventory_items WHERE id = ?",
                String.class, item.toString())).isEqualTo(account.accountId().toString());
        assertThat(statusOf(item)).isEqualTo("EQUIPPED");
    }

    @Test
    void buyAndEquipItemPersistsTheRequestedTypeAndEffect() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });

        UUID item = InventoryItemFixtures.buyAndEquipItem(itemConfirmed, itemEquip, jdbcTemplate, account,
                InventoryItemFixtures.BOOST_COINS, InventoryItemFixtures.BOOST_COINS_EFFECT, this::trackEvent);

        assertThat(jdbcTemplate.queryForObject("SELECT item_type FROM inventory_items WHERE id = ?", String.class,
                item.toString())).isEqualTo(InventoryItemFixtures.BOOST_COINS);
        assertThat(jdbcTemplate.queryForObject("SELECT item_effect FROM inventory_items WHERE id = ?",
                String.class, item.toString())).isEqualTo(InventoryItemFixtures.BOOST_COINS_EFFECT);
    }

    @Test
    void deleteItemsOfRemovesTheItemsAndBothOutboxRowsOfAMessageRouteItem() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        UUID item = InventoryItemFixtures.buyAndEquipItem(itemConfirmed, itemEquip, jdbcTemplate, account,
                this::trackEvent);
        assertThat(outboxRowsOf(item) + outboxRowsOf(account.accountId())).isEqualTo(2);

        InventoryItemFixtures.deleteItemsOf(jdbcTemplate, account.accountId());

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_items WHERE account_id = ?",
                Integer.class, account.accountId().toString())).isZero();
        assertThat(outboxRowsOf(item)).isZero();
        assertThat(outboxRowsOf(account.accountId())).isZero();
    }

    @Test
    void createAvailablePersistsAnAvailableItemWithItsCreditEvent() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });

        UUID itemId = InventoryItemFixtures.createAvailable(transactionTemplate, items, account.key(), "ord-1");

        assertThat(statusOf(itemId)).isEqualTo("AVAILABLE");
        assertThat(jdbcTemplate.queryForObject("SELECT account_id FROM inventory_items WHERE id = ?",
                String.class, itemId.toString())).isEqualTo(account.accountId().toString());
        assertThat(remainingUsesOf(itemId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT event_type FROM outbox_events WHERE aggregate_id = ?",
                String.class, itemId.toString())).isEqualTo("ITEM_CREDITED");
    }

    @Test
    void createAvailableForATwoChargeItemStartsWithTwoUses() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });

        UUID itemId = InventoryItemFixtures.createAvailable(transactionTemplate, items, account.key(), "ord-1",
                InventoryItemFixtures.TWO_CHARGE_ITEM);

        assertThat(remainingUsesOf(itemId)).isEqualTo(2);
    }

    @Test
    void createAvailablePersistsTheRequestedScope() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });

        UUID withScope = InventoryItemFixtures.createAvailable(transactionTemplate, items, account.key(), "ord-1",
                InventoryItemFixtures.SINGLE_CHARGE_ITEM, ApplicableChallengeScope.PRACTICAL_ONLY);
        UUID defaultScope = InventoryItemFixtures.createAvailable(transactionTemplate, items, account.key(), "ord-2");

        assertThat(jdbcTemplate.queryForObject("SELECT applicable_challenge_scope FROM inventory_items WHERE id = ?",
                String.class, withScope.toString())).isEqualTo("PRACTICAL_ONLY");
        assertThat(jdbcTemplate.queryForObject("SELECT applicable_challenge_scope FROM inventory_items WHERE id = ?",
                String.class, defaultScope.toString())).isEqualTo("ALL");
    }

    @Test
    void createEquippedLeavesTheItemEquipped() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });

        UUID itemId = InventoryItemFixtures.createEquipped(transactionTemplate, items, equipment, account.key(),
                "ord-1");

        assertThat(statusOf(itemId)).isEqualTo("EQUIPPED");
    }

    @Test
    void reserveMovesAnEquippedItemToReservedForTheChallenge() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });

        UUID itemId = InventoryItemFixtures.createEquipped(transactionTemplate, items, equipment, account.key(),
                "ord-1");
        InventoryItemFixtures.reserve(transactionTemplate, items, account.accountId(), itemId, CHALLENGE_ID);

        assertThat(statusOf(itemId)).isEqualTo("RESERVED");
        assertThat(jdbcTemplate.queryForObject("SELECT reserved_challenge_id FROM inventory_items WHERE id = ?",
                String.class, itemId.toString())).isEqualTo(CHALLENGE_ID);
    }

    @Test
    void reserveRejectsAnItemOfAnotherAccount() {
        StudentAccountFixtures.CreatedAccount owner = createAccount(acc -> { });
        StudentAccountFixtures.CreatedAccount other = createAccount(acc -> { });
        UUID itemId = InventoryItemFixtures.createEquipped(transactionTemplate, items, equipment, owner.key(),
                "ord-1");

        assertThatExceptionOfType(ItemNotAvailableException.class).isThrownBy(() ->
                InventoryItemFixtures.reserve(transactionTemplate, items, other.accountId(), itemId, CHALLENGE_ID));

        assertThat(statusOf(itemId)).isEqualTo("EQUIPPED");
    }

    @Test
    void createConsumedOfASingleChargeItemEndsConsumedByTheChallenge() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });

        UUID itemId = InventoryItemFixtures.createConsumed(transactionTemplate, items, equipment, account.key(),
                account.accountId(), "ord-1", CHALLENGE_ID);

        assertThat(statusOf(itemId)).isEqualTo("CONSUMED");
        assertThat(remainingUsesOf(itemId)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT consumed_challenge_id FROM inventory_items WHERE id = ?",
                String.class, itemId.toString())).isEqualTo(CHALLENGE_ID);
    }

    @Test
    void createConsumedOfATwoChargeItemGoesBackToItsRowWithOneUseLeft() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });

        UUID itemId = InventoryItemFixtures.createConsumed(transactionTemplate, items, equipment, account.key(),
                account.accountId(), "ord-1", CHALLENGE_ID, InventoryItemFixtures.TWO_CHARGE_ITEM);

        assertThat(statusOf(itemId)).isEqualTo("EQUIPPED");
        assertThat(remainingUsesOf(itemId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT reserved_challenge_id FROM inventory_items WHERE id = ?",
                String.class, itemId.toString())).isNull();
    }

    private String statusOf(UUID itemId) {
        return jdbcTemplate.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class,
                itemId.toString());
    }

    private int remainingUsesOf(UUID itemId) {
        return jdbcTemplate.queryForObject("SELECT remaining_uses FROM inventory_items WHERE id = ?",
                Integer.class, itemId.toString());
    }

    private int outboxRowsOf(UUID aggregateId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?",
                Integer.class, aggregateId.toString());
    }
}
