package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.support.MySqlTestImage;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * V20261031134916__inventory_items_equipped_row.sql over rows written before it.
 * AbstractMySqlIntegrationTest migrates an empty database, so it never runs the
 * two UPDATEs that give a row to the equipped items. This test stops Flyway at
 * the version before, loads one item per status and scope, and applies the rest.
 * It applies every later migration too, so it also covers
 * V20261108003000__inventory_items_usable_in_exams.sql (tpi-market#352), which
 * removes the NO_EXAMS scope and the EXERCISES_ONLY row from those same rows, and
 * V20261108003100__inventory_items_all_challenges_row.sql, which adds the
 * ALL_CHALLENGES row only for items of scope ALL and makes the scope required (NULL becomes ALL).
 * It has its own MySQL container: the shared one is already fully migrated.
 */
class InventoryItemsEquippedRowMigrationTest {
    private static final String VERSION_BEFORE = "20261027120000";
    private static final String CREATOR = "11111111-1111-1111-1111-111111111111";
    private static final String SYSTEM_USER = "00000000-0000-0000-0000-000000000000";

    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImage.image())
            .withCommand("--log-bin-trust-function-creators=1")
            .withTmpFs(Map.of("/var/lib/mysql", "rw"))
            .withStartupTimeoutSeconds(300);

    private static final Map<String, String> ITEMS = new HashMap<>();

    @BeforeAll
    static void migrateOverOldRows() throws SQLException {
        MYSQL.start();
        flyway(VERSION_BEFORE).migrate();
        try (Connection connection = connect()) {
            try (Statement statement = connection.createStatement()) {
                // Fixture-only INSERTs, without the account: off for this session only.
                statement.execute("SET FOREIGN_KEY_CHECKS = 0");
            }
            insert(connection, "equippedPractical", "EQUIPPED", "PRACTICAL_ONLY");
            insert(connection, "equippedTheoretical", "EQUIPPED", "THEORETICAL_ONLY");
            insert(connection, "equippedNoExams", "EQUIPPED", "NO_EXAMS");
            insert(connection, "equippedAll", "EQUIPPED", "ALL");
            insert(connection, "equippedNoScope", "EQUIPPED", null);
            insert(connection, "available", "AVAILABLE", "PRACTICAL_ONLY");
            insert(connection, "reserved", "RESERVED", "PRACTICAL_ONLY");
            insert(connection, "consumed", "CONSUMED", "PRACTICAL_ONLY");
            insert(connection, "availableNoExams", "AVAILABLE", "NO_EXAMS");
            insert(connection, "revoked", "REVOKED", "THEORETICAL_ONLY");
        }
        flyway(null).migrate();
    }

    @AfterAll
    static void stopContainer() {
        MYSQL.stop();
    }

    @Test
    void equippedItemsOfASingleRowScopeGetThatRow() throws SQLException {
        assertEquals(Arrays.asList("EQUIPPED", "PRACTICAL", SYSTEM_USER), item("equippedPractical"));
        assertEquals(Arrays.asList("EQUIPPED", "THEORETICAL", SYSTEM_USER), item("equippedTheoretical"));
    }

    @Test
    void noExamsItemsBecomeAllNotUsableInExamsAndLeaveTheExercisesOnlyRow() throws SQLException {
        assertEquals(Arrays.asList("AVAILABLE", null, SYSTEM_USER), item("equippedNoExams"));
        assertEquals(Arrays.asList("ALL", "0"), scopeAndExams("equippedNoExams"));
        assertEquals(Arrays.asList("AVAILABLE", null, SYSTEM_USER), item("availableNoExams"));
        assertEquals(Arrays.asList("ALL", "0"), scopeAndExams("availableNoExams"));
    }

    @Test
    void theOtherItemsStayUsableInExamsWithTheirScope() throws SQLException {
        assertEquals(Arrays.asList("PRACTICAL_ONLY", "1"), scopeAndExams("equippedPractical"));
        assertEquals(Arrays.asList("THEORETICAL_ONLY", "1"), scopeAndExams("equippedTheoretical"));
        assertEquals(Arrays.asList("ALL", "1"), scopeAndExams("equippedAll"));
        assertEquals(Arrays.asList("ALL", "1"), scopeAndExams("equippedNoScope"));
    }

    @Test
    void equippedItemsThatAdmitTwoRowsAreUnequippedWithoutRow() throws SQLException {
        assertEquals(Arrays.asList("AVAILABLE", null, SYSTEM_USER), item("equippedAll"));
        assertEquals(Arrays.asList("AVAILABLE", null, SYSTEM_USER), item("equippedNoScope"));
    }

    @Test
    void otherItemsAreNotTouched() throws SQLException {
        for (String name : List.of("available", "reserved", "consumed", "revoked")) {
            List<String> row = item(name);
            assertEquals(null, row.get(1), name);
            assertEquals(CREATOR, row.get(2), name);
        }
        assertEquals("AVAILABLE", item("available").get(0));
        assertEquals("RESERVED", item("reserved").get(0));
        assertEquals("CONSUMED", item("consumed").get(0));
        assertEquals("REVOKED", item("revoked").get(0));
    }

    /** The update trigger audits every reassignment, and the others keep their only version. */
    @Test
    void auditMirrorHasANewVersionOnlyForTheReassignedItems() throws SQLException {
        assertEquals(List.of(Arrays.asList("EQUIPPED", null), Arrays.asList("EQUIPPED", "PRACTICAL")),
                audit("equippedPractical"));
        // EXERCISES_ONLY first, then the scope moves to ALL and the item leaves the row.
        assertEquals(List.of(Arrays.asList("EQUIPPED", null), Arrays.asList("EQUIPPED", "EXERCISES_ONLY"),
                Arrays.asList("EQUIPPED", "EXERCISES_ONLY"), Arrays.asList("AVAILABLE", null)),
                audit("equippedNoExams"));
        assertEquals(List.of(Arrays.asList("EQUIPPED", null), Arrays.asList("AVAILABLE", null)),
                audit("equippedAll"));
        // Unequipped first, then V20261108003100 fills the missing scope with ALL.
        assertEquals(List.of(Arrays.asList("EQUIPPED", null), Arrays.asList("AVAILABLE", null),
                Arrays.asList("AVAILABLE", null)), audit("equippedNoScope"));
        for (String name : List.of("available", "reserved", "consumed", "revoked")) {
            assertEquals(1, audit(name).size(), name);
        }
    }

    /**
     * A later migration that recreates the triggers (the item icon, the consumption rule of
     * tpi-accounting#148, the factor of tpi-accounting#439) must keep the row: both triggers
     * list the columns one by one, so a missing one is lost from the mirror silently.
     */
    @Test
    void auditMirrorKeepsTheRowTheIconAndTheConsumptionRuleOfANewItem() throws SQLException {
        String id = UUID.randomUUID().toString();
        try (Connection connection = connect()) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET FOREIGN_KEY_CHECKS = 0");
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type,"
                            + " item_effect, applicable_challenge_scope, icon_shape, icon_variant,"
                            + " consumption_rule, multiplier, order_id, status, max_charges, remaining_uses,"
                            + " equipped_row, created_user, last_updated_user) VALUES (?, ?, ?, 'Boost',"
                            + " 'BOOST_COINS', 'BOOST_COINS', 'ALL', 3, 'azure', 'CONSUME_ON_PASS_ONLY', 2.75, ?,"
                            + " 'EQUIPPED', 2, 2, 'THEORETICAL', ?, ?)")) {
                insert.setString(1, id);
                insert.setString(2, UUID.randomUUID().toString());
                insert.setString(3, UUID.randomUUID().toString());
                insert.setString(4, UUID.randomUUID().toString());
                insert.setString(5, CREATOR);
                insert.setString(6, CREATOR);
                insert.executeUpdate();
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE inventory_items SET equipped_row = 'PRACTICAL' WHERE id = ?")) {
                update.setString(1, id);
                update.executeUpdate();
            }
        }

        List<List<String>> rows = new ArrayList<>();
        try (Connection connection = connect();
             PreparedStatement select = connection.prepareStatement(
                     "SELECT equipped_row, icon_shape, icon_variant, consumption_rule, multiplier"
                             + " FROM inventory_items_audit WHERE id = ? ORDER BY version")) {
            select.setString(1, id);
            try (ResultSet result = select.executeQuery()) {
                while (result.next()) {
                    rows.add(Arrays.asList(result.getString(1), result.getString(2), result.getString(3),
                            result.getString(4), result.getString(5)));
                }
            }
        }
        assertEquals(List.of(Arrays.asList("THEORETICAL", "3", "azure", "CONSUME_ON_PASS_ONLY", "2.75"),
                Arrays.asList("PRACTICAL", "3", "azure", "CONSUME_ON_PASS_ONLY", "2.75")), rows);
    }

    @Test
    void allChallengesIsOnlyForAnItemOfScopeAllAndTheScopeIsRequired() {
        assertDoesNotThrow(() -> insertEquipped("ALL", "ALL_CHALLENGES"));
        assertThrows(SQLException.class, () -> insertEquipped(null, "PRACTICAL"));
        assertThrows(SQLException.class, () -> insertEquipped("PRACTICAL_ONLY", "ALL_CHALLENGES"));
        assertThrows(SQLException.class, () -> insertEquipped("THEORETICAL_ONLY", "ALL_CHALLENGES"));
        assertThrows(SQLException.class, () -> insertEquipped("ALL", "EXERCISES_ONLY"));
    }

    private static void insertEquipped(String scope, String row) throws SQLException {
        try (Connection connection = connect()) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET FOREIGN_KEY_CHECKS = 0");
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type,"
                            + " item_effect, applicable_challenge_scope, usable_in_exams, order_id, status,"
                            + " max_charges, remaining_uses, equipped_row, created_user, last_updated_user)"
                            + " VALUES (?, ?, ?, 'Shield', 'SHIELD', 'ABSORB_FAILURE', ?, 1, ?, 'EQUIPPED', 1, 1,"
                            + " ?, ?, ?)")) {
                insert.setString(1, UUID.randomUUID().toString());
                insert.setString(2, UUID.randomUUID().toString());
                insert.setString(3, UUID.randomUUID().toString());
                insert.setString(4, scope);
                insert.setString(5, UUID.randomUUID().toString());
                insert.setString(6, row);
                insert.setString(7, CREATOR);
                insert.setString(8, CREATOR);
                insert.executeUpdate();
            }
        }
    }

    private static Flyway flyway(String target) {
        var config = Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration");
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
    }

    private static void insert(Connection connection, String name, String status, String scope)
            throws SQLException {
        String id = UUID.randomUUID().toString();
        ITEMS.put(name, id);
        boolean consumed = "CONSUMED".equals(status);
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type, item_effect,"
                        + " applicable_challenge_scope, order_id, status, max_charges, remaining_uses,"
                        + " reserved_challenge_id, consumed_challenge_id, created_user, last_updated_user)"
                        + " VALUES (?, ?, ?, 'Shield', 'SHIELD', 'ABSORB_FAILURE', ?, ?, ?, 1, ?, ?, ?, ?, ?)")) {
            insert.setString(1, id);
            insert.setString(2, UUID.randomUUID().toString());
            insert.setString(3, UUID.randomUUID().toString());
            insert.setString(4, scope);
            insert.setString(5, UUID.randomUUID().toString());
            insert.setString(6, status);
            insert.setInt(7, consumed ? 0 : 1);
            insert.setString(8, "RESERVED".equals(status) ? UUID.randomUUID().toString() : null);
            insert.setString(9, consumed ? UUID.randomUUID().toString() : null);
            insert.setString(10, CREATOR);
            insert.setString(11, CREATOR);
            insert.executeUpdate();
        }
    }

    private static List<String> scopeAndExams(String name) throws SQLException {
        try (Connection connection = connect();
             PreparedStatement select = connection.prepareStatement(
                     "SELECT applicable_challenge_scope, usable_in_exams FROM inventory_items WHERE id = ?")) {
            select.setString(1, ITEMS.get(name));
            try (ResultSet result = select.executeQuery()) {
                result.next();
                return Arrays.asList(result.getString(1), result.getString(2));
            }
        }
    }

    private static List<String> item(String name) throws SQLException {
        try (Connection connection = connect();
             PreparedStatement select = connection.prepareStatement(
                     "SELECT status, equipped_row, last_updated_user FROM inventory_items WHERE id = ?")) {
            select.setString(1, ITEMS.get(name));
            try (ResultSet result = select.executeQuery()) {
                result.next();
                return Arrays.asList(result.getString(1), result.getString(2), result.getString(3));
            }
        }
    }

    private static List<List<String>> audit(String name) throws SQLException {
        List<List<String>> rows = new ArrayList<>();
        try (Connection connection = connect();
             PreparedStatement select = connection.prepareStatement(
                     "SELECT status, equipped_row FROM inventory_items_audit WHERE id = ? ORDER BY version")) {
            select.setString(1, ITEMS.get(name));
            try (ResultSet result = select.executeQuery()) {
                while (result.next()) {
                    rows.add(Arrays.asList(result.getString(1), result.getString(2)));
                }
            }
        }
        return rows;
    }
}
