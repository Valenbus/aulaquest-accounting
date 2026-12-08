package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * V20261007115809__life_holds_without_expiration.sql over rows written before it.
 * AbstractMySqlIntegrationTest migrates an empty database, so it never runs the
 * UPDATE that converts the retired reasons. This test stops Flyway at the version
 * before, loads one hold per status and reason with an old last_updated_datetime,
 * and then applies the rest.
 * It has its own empty database on the shared MySQL: the shared one is already fully migrated.
 * It does not extend AbstractMySqlIntegrationTest, but calling its static helpers starts and
 * migrates the shared container; keep it that way instead of starting a container of its own.
 */
class LifeHoldsWithoutExpirationMigrationTest {
    private static final String VERSION_BEFORE = "20261006120000";
    private static final String OLD_DATETIME = "2026-01-01 01:00:00.000000";
    private static final String CREATOR = "11111111-1111-1111-1111-111111111111";
    private static final String SYSTEM_USER = "00000000-0000-0000-0000-000000000000";

    private static final String DATABASE = "life_holds_migration";
    private static String url;

    private static final Map<String, String> HOLDS = Map.of(
            "PENDING", id(),
            "COMMITTED", id(),
            "CHALLENGE_APPROVED", id(),
            "TTL_EXPIRED", id(),
            "CHALLENGE_CANCELLED", id());

    @BeforeAll
    static void migrateOverOldRows() throws SQLException {
        url = AbstractMySqlIntegrationTest.createEmptyDatabase(DATABASE);
        flyway(VERSION_BEFORE).migrate();
        try (Connection connection = connect()) {
            insertHold(connection, HOLDS.get("PENDING"), "PENDING", null);
            insertHold(connection, HOLDS.get("COMMITTED"), "COMMITTED", null);
            insertHold(connection, HOLDS.get("CHALLENGE_APPROVED"), "RELEASED", "CHALLENGE_APPROVED");
            insertHold(connection, HOLDS.get("TTL_EXPIRED"), "RELEASED", "TTL_EXPIRED");
            insertHold(connection, HOLDS.get("CHALLENGE_CANCELLED"), "RELEASED", "CHALLENGE_CANCELLED");
        }
        flyway(null).migrate();
    }

    @AfterAll
    static void dropDatabase() throws SQLException {
        AbstractMySqlIntegrationTest.dropDatabase(DATABASE);
    }

    @Test
    void retiredReasonsBecomeAbortedAndKeepTheirLastUpdate() throws SQLException {
        for (String reason : List.of("TTL_EXPIRED", "CHALLENGE_CANCELLED")) {
            List<String> row = hold(HOLDS.get(reason));
            assertEquals("CHALLENGE_ABORTED", row.get(0), reason);
            assertEquals(OLD_DATETIME, row.get(1), reason);
            assertEquals(SYSTEM_USER, row.get(2), reason);
        }
    }

    @Test
    void otherHoldsAreNotTouched() throws SQLException {
        assertEquals(Arrays.asList(null, OLD_DATETIME, CREATOR), hold(HOLDS.get("PENDING")));
        assertEquals(Arrays.asList(null, OLD_DATETIME, CREATOR), hold(HOLDS.get("COMMITTED")));
        assertEquals(List.of("CHALLENGE_APPROVED", OLD_DATETIME, CREATOR), hold(HOLDS.get("CHALLENGE_APPROVED")));
    }

    /** The trigger audits the conversion, and the rows already in the mirror are rewritten too. */
    @Test
    void auditMirrorKeepsOnlyCurrentReasonsAndTheOldDate() throws SQLException {
        for (String reason : List.of("TTL_EXPIRED", "CHALLENGE_CANCELLED")) {
            List<List<String>> versions = audit(HOLDS.get(reason));
            assertEquals(2, versions.size(), reason);
            assertEquals(List.of("CHALLENGE_ABORTED", OLD_DATETIME, CREATOR), versions.get(0), reason);
            assertEquals(List.of("CHALLENGE_ABORTED", OLD_DATETIME, SYSTEM_USER), versions.get(1), reason);
        }
        assertEquals(1, audit(HOLDS.get("CHALLENGE_APPROVED")).size());
    }

    @Test
    void expiresAtIsGone() throws SQLException {
        try (Connection connection = connect();
             ResultSet columns = connection.getMetaData()
                     .getColumns(DATABASE, null, "life_holds%", "expires_at")) {
            assertFalse(columns.next());
        }
    }

    private static Flyway flyway(String target) {
        var config = Flyway.configure()
                .dataSource(url, AbstractMySqlIntegrationTest.username(), AbstractMySqlIntegrationTest.password())
                .locations("classpath:db/migration");
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(url, AbstractMySqlIntegrationTest.username(),
                AbstractMySqlIntegrationTest.password());
    }

    /** Fixture-only INSERT, without the account: the FK is off for this session only. */
    private static void insertHold(Connection connection, String id, String status, String reason)
            throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET FOREIGN_KEY_CHECKS = 0");
        }
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO life_holds (id, account_id, student_id, course_id, challenge_id, status,"
                        + " expires_at, release_reason, created_datetime, created_user,"
                        + " last_updated_datetime, last_updated_user)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            insert.setString(1, id);
            insert.setString(2, id());
            insert.setString(3, id());
            insert.setString(4, id());
            insert.setString(5, id());
            insert.setString(6, status);
            insert.setString(7, OLD_DATETIME);
            insert.setString(8, reason);
            insert.setString(9, OLD_DATETIME);
            insert.setString(10, CREATOR);
            insert.setString(11, OLD_DATETIME);
            insert.setString(12, CREATOR);
            insert.executeUpdate();
        }
    }

    private static List<String> hold(String id) throws SQLException {
        List<List<String>> rows = query("SELECT release_reason, DATE_FORMAT(last_updated_datetime, '%Y-%m-%d %H:%i:%s.%f'),"
                + " last_updated_user FROM life_holds WHERE id = ?", id);
        assertEquals(1, rows.size());
        return rows.get(0);
    }

    private static List<List<String>> audit(String id) throws SQLException {
        return query("SELECT release_reason, DATE_FORMAT(last_updated_datetime, '%Y-%m-%d %H:%i:%s.%f'),"
                + " last_updated_user FROM life_holds_audit WHERE id = ? ORDER BY version", id);
    }

    private static List<List<String>> query(String sql, String id) throws SQLException {
        List<List<String>> rows = new ArrayList<>();
        try (Connection connection = connect();
             PreparedStatement select = connection.prepareStatement(sql)) {
            select.setString(1, id);
            try (ResultSet result = select.executeQuery()) {
                while (result.next()) {
                    List<String> row = new ArrayList<>();
                    for (int column = 1; column <= 3; column++) {
                        row.add(result.getString(column));
                    }
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }
}
