package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryItemResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryRole;
import ar.edu.utn.frc.tup.p4.support.InMemoryItemTransitions;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import testconfig.InventoryPersistenceConfiguration;
import testconfig.InventoryWriteIntegrationConfiguration;
import testconfig.InventoryWriteIntegrationConfiguration.TestInventoryAccountPort;
import testconfig.InventoryWriteIntegrationConfiguration.TestInventoryIdentityPort;
import testconfig.InventoryWriteIntegrationConfiguration.TestInventoryOutboxPort;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures.createItemInstance;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A time based boost (tpi-accounting#447, PR A) on a real H2 and in-memory ports: it is credited with
 * no charges and an end date, a repeated order is not credited twice, it never enters a reservation
 * or a preview yet, and the reads show it without charges (the equip summary leaves it out).
 */
@SpringJUnitConfig(classes = {InventoryPersistenceConfiguration.class, InventoryWriteIntegrationConfiguration.class})
class InventoryTimeBasedItemIntegrationTest {

    private static final String STUDENT = "student-1";
    private static final String COURSE = "course-1";
    private static final int DURATION = 90;

    private final InventoryItemService itemService;
    private final InventoryItemTransactionService transactionService;
    private final InventoryQueryService queryService;
    private final InMemoryItemTransitions transitionRows;
    private final TestInventoryAccountPort accountPort;
    private final TestInventoryIdentityPort identityPort;
    private final TestInventoryOutboxPort outboxPort;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;

    private UUID accountId;

    @Autowired
    InventoryTimeBasedItemIntegrationTest(InventoryItemService itemService,
                                          InventoryItemTransactionService transactionService,
                                          InventoryQueryService queryService, InMemoryItemTransitions transitionRows,
                                          TestInventoryAccountPort accountPort,
                                          TestInventoryIdentityPort identityPort,
                                          TestInventoryOutboxPort outboxPort,
                                          PlatformTransactionManager manager, DataSource dataSource) {
        this.itemService = itemService;
        this.transactionService = transactionService;
        this.queryService = queryService;
        this.transitionRows = transitionRows;
        this.accountPort = accountPort;
        this.identityPort = identityPort;
        this.outboxPort = outboxPort;
        this.transaction = new TransactionTemplate(manager);
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void cleanUpAndSeedAccount() {
        jdbc.update("delete from inventory_item_transitions");
        jdbc.update("delete from inventory_items");
        jdbc.update("delete from student_accounts");
        outboxPort.reset();
        identityPort.anonymous();
        accountId = UUID.randomUUID();
        accountPort.seed(accountId, STUDENT, COURSE, true, 2, 1, new BigDecimal("1000.00"), new BigDecimal("150.00"));
        jdbc.update("insert into student_accounts (id) values (?)", accountId);
    }

    @Test
    @DisplayName("a time based boost is credited with null expiry and activates its countdown on first equip")
    void aTimeBasedBoostIsStoredWithItsEndDate() {
        UUID item = creditTimeBased("ord-ttl-1", "BOOST_XP", DURATION);

        assertNull(jdbc.queryForObject("select max_charges from inventory_items where id = ?", Integer.class, item));
        assertNull(jdbc.queryForObject("select remaining_uses from inventory_items where id = ?", Integer.class,
                item));
        assertEquals(DURATION, jdbc.queryForObject("select duration_minutes from inventory_items where id = ?",
                Integer.class, item));
        OffsetDateTime created = jdbc.queryForObject("select created_datetime from inventory_items where id = ?",
                OffsetDateTime.class, item);
        OffsetDateTime expiresBeforeEquip = jdbc.queryForObject("select expires_datetime from inventory_items where id = ?",
                OffsetDateTime.class, item);
        assertNotNull(created);
        assertNull(expiresBeforeEquip, "expires_datetime must be NULL before first equip");
        assertNull(jdbc.queryForObject("select consumption_rule from inventory_items where id = ?", String.class,
                item));
        assertEquals("AVAILABLE", jdbc.queryForObject("select status from inventory_items where id = ?",
                String.class, item));

        // Equip the item for the first time: activates the clock
        equip(item);
        OffsetDateTime expiresAfterEquip = jdbc.queryForObject("select expires_datetime from inventory_items where id = ?",
                OffsetDateTime.class, item);
        assertNotNull(expiresAfterEquip, "expires_datetime must be set after first equip");
        assertEquals("EQUIPPED", jdbc.queryForObject("select status from inventory_items where id = ?",
                String.class, item));
    }

    @Test
    @DisplayName("the ACQUIRED movement of a time based boost has no charges to count: remaining_uses_after is null")
    void theAcquiredMovementHasNoRemainingUses() {
        UUID item = creditTimeBased("ord-ttl-2", "BOOST_COINS", DURATION);

        List<InventoryItemTransitionEntity> acquired = rowsOf(item);
        assertEquals(1, acquired.size());
        assertEquals(ItemTransitionType.ACQUIRED, acquired.get(0).getTransitionType());
        assertNull(acquired.get(0).getRemainingUsesAfter());
    }

    @Test
    @DisplayName("the same time based order twice is credited once and answers with the same item")
    void aRepeatedTimeBasedOrderCreatesNoSecondRow() {
        UUID first = creditTimeBased("ord-ttl-3", "BOOST_XP", DURATION);
        outboxPort.reset();

        UUID second = creditTimeBased("ord-ttl-3", "BOOST_XP", DURATION);

        assertEquals(first, second);
        assertEquals(1, jdbc.queryForObject("select count(*) from inventory_items where account_id = ?",
                Integer.class, accountId));
        assertEquals(1, rowsOf(first).size());
    }

    @Test
    @DisplayName("a valid equipped time based boost is reserved with the item with charges (PR B)")
    void aValidEquippedTimeBasedBoostEntersAChallenge() {
        UUID ttl = creditTimeBased("ord-ttl-4", "BOOST_XP", DURATION);
        UUID shield = creditWithCharges("ord-shield-4", "SHIELD", "ABSORB_FAILURE");
        equip(ttl, shield);

        List<ReservedItem> reserved = transaction.execute(status -> itemService.reserveApplicableItemsForChallenge(
                accountId, "chl-guard", "PRACTICAL", ItemSelectionFilter.none(), false));

        assertEquals(java.util.Set.of(ttl, shield),
                reserved.stream().map(ReservedItem::itemInstanceId).collect(java.util.stream.Collectors.toSet()));
        assertEquals("RESERVED", jdbc.queryForObject("select status from inventory_items where id = ?",
                String.class, ttl));
    }

    @Test
    @DisplayName("the inventory lists a time based boost with null charges, duration_minutes, and null expiry until equipped")
    void theInventoryShowsATimeBasedBoostWithoutCharges() {
        UUID ttl = creditTimeBased("ord-ttl-6", "BOOST_XP", DURATION);
        UUID shield = creditWithCharges("ord-shield-6", "SHIELD", "ABSORB_FAILURE");
        identityPort.actAs(STUDENT, InventoryRole.ALUMNO);

        List<InventoryItemResponse> items = queryService.getMyInventory(COURSE).items();

        InventoryItemResponse timeBased = items.stream().filter(i -> i.itemInstanceId().equals(ttl)).findFirst()
                .orElseThrow();
        assertNull(timeBased.maxCharges());
        assertNull(timeBased.remainingUses());
        assertEquals(DURATION, timeBased.durationMinutes());
        assertNull(timeBased.expiresAt(), "not activated yet");
        InventoryItemResponse withCharges = items.stream().filter(i -> i.itemInstanceId().equals(shield))
                .findFirst().orElseThrow();
        assertEquals(1, withCharges.maxCharges());
        assertNull(withCharges.durationMinutes());
        assertNull(withCharges.expiresAt());

        // Now equip the TTL item: expires_at becomes non-null
        equip(ttl);
        List<InventoryItemResponse> itemsAfter = queryService.getMyInventory(COURSE).items();
        InventoryItemResponse activated = itemsAfter.stream().filter(i -> i.itemInstanceId().equals(ttl)).findFirst()
                .orElseThrow();
        assertNotNull(activated.expiresAt(), "activated on first equip");
        assertEquals(DURATION, activated.durationMinutes());
    }

    @Test
    @DisplayName("the equip summary leaves a time based boost out and keeps the lives, the balance and the shield")
    void theEquipSummaryOmitsTimeBasedBoosts() {
        creditTimeBased("ord-ttl-7", "BOOST_XP", DURATION);
        UUID shield = creditWithCharges("ord-shield-7", "SHIELD", "ABSORB_FAILURE");
        identityPort.actAs("roadmap", InventoryRole.MS);

        EquipSummaryResponse summary = queryService.getEquipSummary(STUDENT, COURSE);

        assertEquals(List.of(shield), summary.items().stream().map(i -> i.itemInstanceId()).toList());
        assertEquals(2, summary.currentLives());
        assertEquals(1, summary.reservedLives());
        assertEquals(new BigDecimal("850.00"), summary.availableBalance());
    }

    // The table of transitions lives in MySQL: this configuration keeps its rows in memory.
    private List<InventoryItemTransitionEntity> rowsOf(UUID item) {
        return transitionRows.rows().stream().filter(row -> row.getItemId().equals(item)).toList();
    }

    private void equip(UUID... items) {
        transaction.executeWithoutResult(status -> transactionService.equipItems("evt-eq-" + items[0],
                new ItemEquipRequested(STUDENT, COURSE, List.of(items), EquipmentRow.PRACTICAL)));
    }

    private UUID creditTimeBased(String orderId, String effect, int minutes) {
        ItemConfirmed confirmed = new ItemConfirmed(STUDENT, COURSE, orderId, "cat-ttl", "Boost", effect, effect,
                null, "ALL", null, null, null, InventoryItemFixtures.factorNodeFor(effect),
                JsonNodeFactory.instance.numberNode(minutes), BooleanNode.TRUE);
        return transaction.execute(status -> createItemInstance(itemService, "evt-" + orderId, confirmed).getId());
    }

    private UUID creditWithCharges(String orderId, String type, String effect) {
        ItemConfirmed confirmed = new ItemConfirmed(STUDENT, COURSE, orderId, "cat-shield", "Escudo", type, effect,
                1, "ALL", null, null, null, InventoryItemFixtures.factorNodeFor(effect), null, BooleanNode.TRUE);
        return transaction.execute(status -> createItemInstance(itemService, "evt-" + orderId, confirmed).getId());
    }
}
