package ar.edu.utn.frc.tup.p4.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.StudentAccountFixtures;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.context.TestPropertySource;

/**
 * The registry of item transitions against MySQL: its unique key, its foreign keys, its CHECKs,
 * its ENUMs and the audit trigger of an append-only table. None of it exists in H2.
 */
@TestPropertySource(properties = {
        "app.inventory.writer.enabled=true",
        "spring.kafka.listener.auto-startup=false"
})
class InventoryItemTransitionRepositoryMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String INSERT_RAW = "INSERT INTO inventory_item_transitions (id, account_id, item_id,"
            + " challenge_id, transition_type, from_status, to_status, charge_spent, remaining_uses_after,"
            + " created_user, last_updated_user) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    // Rows a challenge wrote: crediting the item of the fixture already leaves an ACQUIRED one.
    private static final String COUNT_ROWS =
            "SELECT COUNT(*) FROM inventory_item_transitions WHERE item_id = ? AND challenge_id IS NOT NULL";

    @Autowired
    private InventoryItemTransitionRepository registry;
    @Autowired
    private InventoryItemRepository itemRepository;
    @Autowired
    private InventoryItemService items;
    @Autowired
    private InventoryItemTransactionService equipment;

    @Override
    protected void deleteDomainData(UUID accountId) {
        jdbcTemplate.update("DELETE FROM inventory_item_transitions_audit WHERE account_id = ?",
                accountId.toString());
        InventoryItemFixtures.deleteItemsOf(jdbcTemplate, accountId);
    }

    @Test
    void aDuplicateOfTheSameItemAttemptAndKindInsertsNothingAndKeepsTheFirstRow() {
        Target target = target();
        String attempt = id();

        int first = reserveAndRegister(target, attempt);
        String firstId = rowId(target.item(), attempt, "RESERVED");
        int second = registerAgain(target, attempt);

        assertEquals(1, first);
        assertEquals(0, second);
        assertEquals(1, rows(target.item()));
        assertEquals(firstId, rowId(target.item(), attempt, "RESERVED"));
    }

    @Test
    void theSameItemInAnotherAttemptOrOfAnotherKindIsAnotherRow() {
        Target target = target();
        String attemptA = id();
        String attemptB = id();

        insert(target, attemptA, "RESERVED", "EQUIPPED", "RESERVED", 0, 3);
        insert(target, attemptB, "RESERVED", "EQUIPPED", "RESERVED", 0, 3);
        insert(target, attemptA, "RELEASED", "RESERVED", "AVAILABLE", 0, 3);
        insert(target, attemptB, "RESOLVED", "RESERVED", "AVAILABLE", 1, 2);

        assertEquals(4, rows(target.item()));
        assertThrows(DuplicateKeyException.class,
                () -> insert(target, attemptA, "RESERVED", "EQUIPPED", "RESERVED", 0, 3));
        assertEquals(4, rows(target.item()));
    }

    @Test
    void theSameAttemptAndKindOnAnotherItemIsAnotherRow() {
        Target first = target();
        Target second = target();
        String attempt = id();

        insert(first, attempt, "RESERVED", "EQUIPPED", "RESERVED", 0, 3);
        insert(second, attempt, "RESERVED", "EQUIPPED", "RESERVED", 0, 3);

        assertEquals(1, rows(first.item()));
        assertEquals(1, rows(second.item()));
    }

    static Stream<Arguments> validRows() {
        return Stream.of(
                Arguments.of("RESERVED", "EQUIPPED", "RESERVED", 0, 3),
                Arguments.of("RELEASED", "RESERVED", "AVAILABLE", 0, 3),
                Arguments.of("RELEASED", "RESERVED", "EQUIPPED", 0, 3),
                Arguments.of("RESOLVED", "RESERVED", "AVAILABLE", 0, 3),
                Arguments.of("RESOLVED", "RESERVED", "AVAILABLE", 1, 2),
                Arguments.of("RESOLVED", "RESERVED", "EQUIPPED", 0, 3),
                Arguments.of("RESOLVED", "RESERVED", "EQUIPPED", 1, 2),
                Arguments.of("RESOLVED", "RESERVED", "CONSUMED", 1, 0),
                // A late closure (#588): the item is back in its row, or reserved by another attempt.
                Arguments.of("RESOLVED", "EQUIPPED", "EQUIPPED", 0, 3),
                Arguments.of("RESOLVED", "AVAILABLE", "AVAILABLE", 1, 2),
                Arguments.of("RESOLVED", "EQUIPPED", "CONSUMED", 1, 0),
                Arguments.of("RESOLVED", "RESERVED", "RESERVED", 1, 1));
    }

    @ParameterizedTest(name = "{0} {1} to {2}, spent={3}, left={4}")
    @MethodSource("validRows")
    void everyLegitimateTransitionIsAccepted(String type, String from, String to, int spent, int left) {
        Target target = target();

        insert(target, id(), type, from, to, spent, left);

        assertEquals(1, rows(target.item()));
    }

    static Stream<Arguments> invalidRows() {
        return Stream.of(
                Arguments.of("a reservation that does not come from EQUIPPED", "RESERVED", "AVAILABLE", "RESERVED", 0, 3),
                Arguments.of("a reservation that does not end RESERVED", "RESERVED", "EQUIPPED", "AVAILABLE", 0, 3),
                Arguments.of("a release that ends CONSUMED", "RELEASED", "RESERVED", "CONSUMED", 0, 0),
                Arguments.of("a release that does not come from RESERVED", "RELEASED", "EQUIPPED", "AVAILABLE", 0, 3),
                Arguments.of("a resolution that does not come from RESERVED", "RESOLVED", "EQUIPPED", "AVAILABLE", 0, 3),
                Arguments.of("a resolution that stays RESERVED", "RESOLVED", "RESERVED", "RESERVED", 0, 3),
                Arguments.of("a late resolution that moves an item between rows", "RESOLVED", "EQUIPPED", "AVAILABLE",
                        0, 3),
                Arguments.of("a charge spent by a reservation", "RESERVED", "EQUIPPED", "RESERVED", 1, 3),
                Arguments.of("a charge spent by a release", "RELEASED", "RESERVED", "AVAILABLE", 1, 3),
                Arguments.of("an item consumed without spending a charge", "RESOLVED", "RESERVED", "CONSUMED", 0, 0),
                Arguments.of("an item consumed with charges left", "RESOLVED", "RESERVED", "CONSUMED", 1, 1),
                Arguments.of("a charge spent that leaves the item AVAILABLE with none left", "RESOLVED", "RESERVED",
                        "AVAILABLE", 1, 0),
                Arguments.of("a charge spent that leaves the item EQUIPPED with none left", "RESOLVED", "RESERVED",
                        "EQUIPPED", 1, 0),
                Arguments.of("negative charges left", "RESOLVED", "RESERVED", "AVAILABLE", 1, -1));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidRows")
    void theCheckRejectsAnIncoherentTransitionAndLeavesNothing(String why, String type, String from, String to,
                                                               int spent, int left) {
        Target target = target();

        assertThrows(DataAccessException.class, () -> insert(target, id(), type, from, to, spent, left), why);

        assertEquals(0, rows(target.item()));
    }

    @Test
    void aChallengeNeverRevokesAnItem() {
        Target target = target();

        assertThrows(DataAccessException.class,
                () -> insert(target, id(), "RESOLVED", "RESERVED", "REVOKED", 0, 1));
        assertThrows(DataAccessException.class,
                () -> insert(target, id(), "REVOKED", "RESERVED", "AVAILABLE", 0, 1));

        assertEquals(0, rows(target.item()));
    }

    @Test
    void theForeignKeysRejectAnItemOrAnAccountThatDoNotExist() {
        Target target = target();

        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(INSERT_RAW, id(),
                target.account().toString(), UUID.randomUUID().toString(), id(), "RESERVED", "EQUIPPED",
                "RESERVED", 0, 3, SystemActor.SYSTEM_USER_ID, SystemActor.SYSTEM_USER_ID));
        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(INSERT_RAW, id(),
                UUID.randomUUID().toString(), target.item().toString(), id(), "RESERVED", "EQUIPPED",
                "RESERVED", 0, 3, SystemActor.SYSTEM_USER_ID, SystemActor.SYSTEM_USER_ID));
        assertEquals(0, rows(target.item()));
    }

    @Test
    void anItemWithTransitionsCannotBeDeleted() {
        Target target = target();
        insert(target, id(), "RESERVED", "EQUIPPED", "RESERVED", 0, 3);

        assertThrows(DataIntegrityViolationException.class,
                () -> jdbcTemplate.update("DELETE FROM inventory_items WHERE id = ?", target.item().toString()));
    }

    @Test
    void theRowStoresTheTechnicalActorAndIsActive() {
        Target target = target();
        String attempt = id();
        reserveAndRegister(target, attempt);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT * FROM inventory_item_transitions WHERE item_id = ? AND challenge_id = ?",
                target.item().toString(), attempt);

        assertEquals(SystemActor.SYSTEM_USER_ID, row.get("created_user"));
        assertEquals(SystemActor.SYSTEM_USER_ID, row.get("last_updated_user"));
        assertEquals(Boolean.TRUE, row.get("is_active"));
        assertNotNull(row.get("created_datetime"));
        assertEquals("RESERVED", row.get("transition_type"));
        assertEquals("EQUIPPED", row.get("from_status"));
        assertEquals("RESERVED", row.get("to_status"));
        assertEquals(target.account().toString(), row.get("account_id"));
        assertEquals(attempt, row.get("challenge_id"));
    }

    @ParameterizedTest(name = "{0} {1} to {2}, spent={3}, left={4}")
    @MethodSource("validRows")
    void theInsertTriggerCopiesEveryColumnOfEveryKindOfRowToTheAuditTable(String type, String from, String to,
                                                                          int spent, int left) {
        Target target = target();
        String attempt = id();
        insert(target, attempt, type, from, to, spent, left);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT * FROM inventory_item_transitions WHERE item_id = ? AND challenge_id = ?",
                target.item().toString(), attempt);
        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "SELECT * FROM inventory_item_transitions_audit WHERE item_id = ? AND challenge_id = ?",
                target.item().toString(), attempt);

        for (String column : row.keySet()) {
            assertEquals(row.get(column), audit.get(column), column);
        }
        assertEquals(type, audit.get("transition_type"));
        assertEquals(from, audit.get("from_status"));
        assertEquals(to, audit.get("to_status"));
    }

    @Test
    void aDuplicateInsertLeavesNoNewAuditRow() {
        Target target = target();
        String attempt = id();
        reserveAndRegister(target, attempt);

        registerAgain(target, attempt);

        assertEquals(1, auditRows(target.item()));
        assertTrue(rows(target.item()) == 1);
    }

    // ---- helpers ------------------------------------------------------------------------------

    private record Target(UUID account, UUID item, StudentAccountFixtures.CreatedAccount created) { }

    private Target target() {
        StudentAccountFixtures.CreatedAccount created = createAccount(account -> { });
        UUID item = InventoryItemFixtures.createEquipped(transactionTemplate, items, equipment, created.key(),
                UUID.randomUUID().toString());
        return new Target(created.accountId(), item, created);
    }

    /** Reserves the item in its own transaction and registers the row of that reservation through the adapter. */
    private int reserveAndRegister(Target target, String attempt) {
        return transactionTemplate.execute(status -> {
            InventoryItemEntity item = itemRepository.lockById(target.item()).orElseThrow();
            item.reserve(attempt);
            return registry.registerIfAbsent(InventoryItemTransitionEntity.of(UUID.randomUUID(), item, attempt,
                    ItemTransitionType.RESERVED, false));
        });
    }

    /** Registers the same reservation again, from the state the item is in now. */
    private int registerAgain(Target target, String attempt) {
        return transactionTemplate.execute(status -> {
            InventoryItemEntity item = itemRepository.lockById(target.item()).orElseThrow();
            return registry.registerIfAbsent(InventoryItemTransitionEntity.of(UUID.randomUUID(), item, attempt,
                    ItemTransitionType.RESERVED, false));
        });
    }

    private void insert(Target target, String attempt, String type, String from, String to, int spent, int left) {
        jdbcTemplate.update(INSERT_RAW, id(), target.account().toString(), target.item().toString(), attempt, type,
                from, to, spent, left, SystemActor.SYSTEM_USER_ID, SystemActor.SYSTEM_USER_ID);
    }

    private int rows(UUID item) {
        return jdbcTemplate.queryForObject(COUNT_ROWS, Integer.class, item.toString());
    }

    private int auditRows(UUID item) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory_item_transitions_audit WHERE item_id = ? AND challenge_id IS NOT NULL",
                Integer.class,
                item.toString());
    }

    private String rowId(UUID item, String attempt, String type) {
        return jdbcTemplate.queryForObject("SELECT id FROM inventory_item_transitions WHERE item_id = ?"
                + " AND challenge_id = ? AND transition_type = ?", String.class, item.toString(), attempt, type);
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }
}
