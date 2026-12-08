package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the revert of the reservation round protocol (issue #513) on real MySQL. */
class RoundProtocolRevertMigrationTest {
    private static final String BEFORE = "20261116110520";
    private static final String USER = "00000000-0000-0000-0000-000000000000";
    private static final String ORG = "11111111-1111-1111-1111-111111111111";

    @Test
    void leavesOneHoldPerAccountAndAttemptAndDropsTheRoundSchema() throws SQLException {
        String database = "round_protocol_revert";
        String url = AbstractMySqlIntegrationTest.createEmptyDatabase(database);
        try {
            flyway(url, BEFORE).migrate();
            flyway(url, null).migrate();

            assertEquals(List.of("account_id", "challenge_id"), indexColumns(url, "uq_life_holds_account_challenge"));
            assertTrue(isUnique(url, "uq_life_holds_account_challenge"));
            assertTrue(indexColumns(url, "uq_life_holds_pending_attempt").isEmpty());
            assertTrue(indexColumns(url, "uq_life_holds_account_challenge_generation").isEmpty());
            for (String table : List.of("life_holds", "life_holds_audit", "inventory_items",
                    "inventory_items_audit", "inventory_item_transitions", "inventory_item_transitions_audit")) {
                assertFalse(hasColumn(url, table, "reservation_generation"), table);
            }
            assertTrue(tables(url, "challenge_reservation_markers%").isEmpty());
        } finally {
            AbstractMySqlIntegrationTest.dropDatabase(database);
        }
    }

    @Test
    void aRoundMarkerStopsTheMigrationInsteadOfLosingIt() throws SQLException {
        String database = "round_protocol_revert_guard";
        String url = AbstractMySqlIntegrationTest.createEmptyDatabase(database);
        try {
            flyway(url, BEFORE).migrate();
            try (Connection connection = connect(url);
                 PreparedStatement insert = connection.prepareStatement(
                         "INSERT INTO challenge_reservation_markers (id, organization_id, marker_id, marker_type,"
                                 + " generation, released, created_user, last_updated_user)"
                                 + " VALUES (?, ?, ?, 'ROUND', 1, 0, ?, ?)")) {
                insert.setString(1, UUID.randomUUID().toString());
                insert.setString(2, ORG);
                insert.setString(3, UUID.randomUUID().toString());
                insert.setString(4, USER);
                insert.setString(5, USER);
                insert.executeUpdate();
            }
            assertGuardStops(url, "Round protocol revert: challenge_reservation_markers has rows");
        } finally {
            AbstractMySqlIntegrationTest.dropDatabase(database);
        }
    }

    // This branch protects the unique key that the revert restores: a second
    // generation of one attempt would break it, so the guard stops first.
    @Test
    void aLifeHoldOfAnotherGenerationStopsTheMigrationInsteadOfLosingIt() throws SQLException {
        String database = "round_protocol_revert_generation";
        String url = AbstractMySqlIntegrationTest.createEmptyDatabase(database);
        try {
            flyway(url, BEFORE).migrate();
            insertLifeHoldOfGeneration(url, 1);
            assertGuardStops(url, "Round protocol revert: life_holds with reservation_generation <> 0");
        } finally {
            AbstractMySqlIntegrationTest.dropDatabase(database);
        }
    }

    // The failure of a privilege, or of the syntax, is also a FlywayException:
    // only the text that the guard signals proves that it was the guard.
    private static void assertGuardStops(String url, String guardMessage) {
        FlywayException failure = assertThrows(FlywayException.class, () -> flyway(url, null).migrate());
        StringBuilder chain = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            chain.append(cause.getMessage()).append('\n');
        }
        assertTrue(chain.toString().contains(guardMessage), chain.toString());
    }

    private static void insertLifeHoldOfGeneration(String url, int generation) throws SQLException {
        String account = UUID.randomUUID().toString();
        try (Connection connection = connect(url);
             PreparedStatement insertAccount = connection.prepareStatement(
                     "INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id,"
                             + " enrollment_id, total_balance, reserved_balance, current_lives, total_lives_lost,"
                             + " is_active, created_user, last_updated_user)"
                             + " VALUES (?, ?, ?, ?, ?, 0, 0, 3, 0, TRUE, ?, ?)");
             PreparedStatement insertHold = connection.prepareStatement(
                     "INSERT INTO life_holds (id, account_id, student_id, course_id, challenge_id,"
                             + " reservation_generation, created_user, last_updated_user)"
                             + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            insertAccount.setString(1, account);
            insertAccount.setString(2, ORG);
            insertAccount.setString(3, UUID.randomUUID().toString());
            insertAccount.setString(4, UUID.randomUUID().toString());
            insertAccount.setString(5, UUID.randomUUID().toString());
            insertAccount.setString(6, USER);
            insertAccount.setString(7, USER);
            insertAccount.executeUpdate();
            insertHold.setString(1, UUID.randomUUID().toString());
            insertHold.setString(2, account);
            insertHold.setString(3, UUID.randomUUID().toString());
            insertHold.setString(4, UUID.randomUUID().toString());
            insertHold.setString(5, UUID.randomUUID().toString());
            insertHold.setInt(6, generation);
            insertHold.setString(7, USER);
            insertHold.setString(8, USER);
            insertHold.executeUpdate();
        }
    }

    private static List<String> indexColumns(String url, String index) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (Connection connection = connect(url);
             PreparedStatement query = connection.prepareStatement("SELECT column_name FROM information_schema"
                     + ".statistics WHERE table_schema = DATABASE() AND table_name = 'life_holds'"
                     + " AND index_name = ? ORDER BY seq_in_index")) {
            query.setString(1, index);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    columns.add(rows.getString(1));
                }
            }
        }
        return columns;
    }

    private static boolean isUnique(String url, String index) throws SQLException {
        try (Connection connection = connect(url);
             PreparedStatement query = connection.prepareStatement("SELECT MIN(non_unique) FROM information_schema"
                     + ".statistics WHERE table_schema = DATABASE() AND table_name = 'life_holds'"
                     + " AND index_name = ?")) {
            query.setString(1, index);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() && rows.getInt(1) == 0;
            }
        }
    }

    private static boolean hasColumn(String url, String table, String column) throws SQLException {
        try (Connection connection = connect(url);
             PreparedStatement query = connection.prepareStatement("SELECT COUNT(*) FROM information_schema"
                     + ".columns WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?")) {
            query.setString(1, table);
            query.setString(2, column);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() && rows.getInt(1) > 0;
            }
        }
    }

    private static List<String> tables(String url, String pattern) throws SQLException {
        List<String> names = new ArrayList<>();
        try (Connection connection = connect(url);
             PreparedStatement query = connection.prepareStatement("SELECT table_name FROM information_schema"
                     + ".tables WHERE table_schema = DATABASE() AND table_name LIKE ?")) {
            query.setString(1, pattern);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    names.add(rows.getString(1));
                }
            }
        }
        return names;
    }

    private static Flyway flyway(String url, String target) {
        org.flywaydb.core.api.configuration.FluentConfiguration configuration = Flyway.configure()
                .dataSource(url, AbstractMySqlIntegrationTest.username(), AbstractMySqlIntegrationTest.password())
                .locations("classpath:db/migration");
        if (target != null) {
            configuration.target(target);
        }
        return configuration.load();
    }

    private static Connection connect(String url) throws SQLException {
        return DriverManager.getConnection(url, AbstractMySqlIntegrationTest.username(),
                AbstractMySqlIntegrationTest.password());
    }
}
