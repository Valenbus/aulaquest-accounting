package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import ar.edu.utn.frc.tup.p4.support.MySqlTestImage;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verifies organization constraints on a fresh schema against the deployed MySQL version. */
@Testcontainers(disabledWithoutDocker = true)
class OrganizationScopeMigrationTest {

    private static final String USER = "11111111-1111-4111-8111-111111111112";
    private static final String GLOBAL_CONFIGURATION_EVENT = "GLOBAL_CONFIGURATION_CHANGED";
    private static final String CATALOG_EVENT = "PARAMETER_CATALOG_DECLARED";

    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImage.image())
            .withCommand("--log-bin-trust-function-creators=1")
            .withTmpFs(Map.of("/var/lib/mysql", "rw"))
            .withStartupTimeoutSeconds(300);

    @BeforeAll
    static void migrateFreshSchema() {
        MYSQL.start();
        flyway().migrate();
    }

    @AfterAll
    static void stopContainer() {
        MYSQL.stop();
    }

    @Test
    void tenantColumnsAreRequiredAndHaveNoDefault() throws SQLException {
        for (String table : List.of("student_accounts", "student_accounts_audit", "cohort_archive_jobs",
                "cohort_archive_jobs_audit")) {
            assertColumn(table, "NO", null);
        }
        // processed_events keeps a nullable organization because the global configuration
        // event is deduplicated with a null organization; the CHECK constraint, not the
        // column type, is what rejects any other tenant-less row.
        for (String table : List.of("outbox_events", "outbox_events_audit", "processed_events",
                "processed_events_audit", "audit_entries", "audit_entries_audit")) {
            assertColumn(table, "YES", null);
        }
    }

    @Test
    void tenantWritesWithoutOrganizationFail() throws SQLException {
        try (Connection connection = connect()) {
            assertThrows(SQLException.class, () -> insert(connection,
                    "INSERT INTO student_accounts (id, student_id, course_cohort_id, enrollment_id, created_user, "
                            + "last_updated_user) VALUES (?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(), USER, USER));
            assertThrows(SQLException.class, () -> insert(connection,
                    "INSERT INTO cohort_archive_jobs (id, course_cohort_id, status, created_user, last_updated_user) "
                            + "VALUES (?, ?, 'OPEN', ?, ?)",
                    UUID.randomUUID().toString(), UUID.randomUUID().toString(), USER, USER));
            assertThrows(SQLException.class, () -> insertOutbox(connection, null, "COIN_HOLD", "HOLD_CREATED"));
            assertThrows(SQLException.class, () -> insertProcessedEvent(connection, null, "HOLD_CREATE_REQUESTED"));
        }
    }

    @Test
    void tenantWritesWithOrganizationSucceed() throws SQLException {
        try (Connection connection = connect()) {
            assertEquals(1, insert(connection,
                    "INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id, "
                            + "created_user, last_updated_user) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID().toString(), TestOrganizations.TEST_ORGANIZATION_ID, UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(), UUID.randomUUID().toString(), USER, USER));
            assertEquals(1, insert(connection,
                    "INSERT INTO cohort_archive_jobs (id, organization_id, course_cohort_id, status, created_user, "
                            + "last_updated_user) VALUES (?, ?, ?, 'OPEN', ?, ?)",
                    UUID.randomUUID().toString(), TestOrganizations.TEST_ORGANIZATION_ID, UUID.randomUUID().toString(),
                    USER, USER));
            assertEquals(1, insertOutbox(connection, TestOrganizations.TEST_ORGANIZATION_ID, "COIN_HOLD",
                    "HOLD_CREATED"));
            assertEquals(1, insertProcessedEvent(connection, TestOrganizations.TEST_ORGANIZATION_ID,
                    "HOLD_CREATE_REQUESTED"));
            assertEquals(1, insert(connection,
                    "INSERT INTO audit_entries (id, organization_id, action, actor_type, actor, result, details, "
                            + "created_user, last_updated_user) VALUES (?, ?, 'HTTP_REQUEST', 'SERVICE', 'svc', "
                            + "'SUCCESS', '{}', ?, ?)",
                    UUID.randomUUID().toString(), TestOrganizations.TEST_ORGANIZATION_ID, USER, USER));
        }
    }

    @Test
    void globalCatalogCanBeStoredWithoutOrganizationAndIsAuditedWithoutOne() throws SQLException {
        String eventId = UUID.randomUUID().toString();
        try (Connection connection = connect()) {
            insertOutbox(connection, null, "PARAMETER_CATALOG", CATALOG_EVENT, eventId);
            assertNull(organization(connection, "SELECT organization_id FROM outbox_events WHERE event_id = ?", eventId));
            assertNull(organization(connection, "SELECT organization_id FROM outbox_events_audit WHERE event_id = ?",
                    eventId));
            assertThrows(SQLException.class,
                    () -> insertOutbox(connection, null, "COIN_HOLD", "HOLD_CREATED", UUID.randomUUID().toString()));
        }
    }

    @Test
    void globalConfigurationEventsAreDeduplicatedWithoutOrganization() throws SQLException {
        String eventId = UUID.randomUUID().toString();
        String sql = "INSERT INTO processed_events (organization_id, event_id, event_type, source_service, "
                + "processed_at, created_user, last_updated_user) VALUES (NULL, ?, ?, 'tema-12-backoffice-service', "
                + "NOW(6), ?, ?) ON DUPLICATE KEY UPDATE event_id = event_id";
        try (Connection connection = connect()) {
            assertEquals(1, insert(connection, sql, eventId, GLOBAL_CONFIGURATION_EVENT, USER, USER));
            assertEquals(0, insert(connection, sql, eventId, GLOBAL_CONFIGURATION_EVENT, USER, USER));
            assertNull(organization(connection,
                    "SELECT organization_id FROM processed_events WHERE event_id = ?", eventId));
            assertNull(organization(connection,
                    "SELECT organization_id FROM processed_events_audit WHERE event_id = ?", eventId));
            assertThrows(SQLException.class,
                    () -> insertProcessedEvent(connection, null, "HOLD_CREATE_REQUESTED"));
        }
    }

    @Test
    void tenantEventsWithTheSameIdAreScopedByOrganization() throws SQLException {
        String eventId = UUID.randomUUID().toString();
        String sql = "INSERT INTO processed_events (organization_id, event_id, event_type, source_service, "
                + "processed_at, created_user, last_updated_user) VALUES (?, ?, 'HOLD_CREATE_REQUESTED', "
                + "'tema-09-mercado-service', NOW(6), ?, ?) ON DUPLICATE KEY UPDATE event_id = event_id";
        try (Connection connection = connect()) {
            assertEquals(1, insert(connection, sql, TestOrganizations.TEST_ORGANIZATION_ID, eventId, USER, USER));
            assertEquals(1, insert(connection, sql, TestOrganizations.OTHER, eventId, USER, USER));
            assertEquals(0, insert(connection, sql, TestOrganizations.TEST_ORGANIZATION_ID, eventId, USER, USER));
        }
    }

    @Test
    void auditRowsWithoutOrganizationMustBeSystemRows() throws SQLException {
        try (Connection connection = connect()) {
            insert(connection, "INSERT INTO audit_entries (id, organization_id, action, actor_type, actor, result, "
                    + "details, created_user, last_updated_user) VALUES (?, NULL, 'JOB_RUN', 'SYSTEM', 'system', "
                    + "'SUCCESS', '{}', ?, ?)", UUID.randomUUID().toString(), USER, USER);
            assertThrows(SQLException.class, () -> insert(connection,
                    "INSERT INTO audit_entries (id, organization_id, action, actor_type, actor, result, details, "
                            + "created_user, last_updated_user) VALUES (?, NULL, 'HTTP_REQUEST', 'SERVICE', 'svc', "
                            + "'SUCCESS', '{}', ?, ?)",
                    UUID.randomUUID().toString(), USER, USER));
        }
    }

    private static void assertColumn(String table, String nullable, String defaultValue) throws SQLException {
        try (Connection connection = connect(); ResultSet columns = connection.getMetaData()
                .getColumns(MYSQL.getDatabaseName(), null, table, "organization_id")) {
            assertTrue(columns.next(), "organization_id missing from " + table);
            assertEquals(nullable, columns.getString("IS_NULLABLE"), table);
            assertEquals(defaultValue, columns.getString("COLUMN_DEF"), table);
        }
    }

    private static int insertOutbox(Connection connection, String organizationId, String aggregateType,
                                    String eventType) throws SQLException {
        return insertOutbox(connection, organizationId, aggregateType, eventType, UUID.randomUUID().toString());
    }

    private static int insertOutbox(Connection connection, String organizationId, String aggregateType,
                                    String eventType, String eventId) throws SQLException {
        return insert(connection, "INSERT INTO outbox_events (event_id, organization_id, aggregate_type, aggregate_id, "
                        + "partition_key, event_type, payload, created_user, last_updated_user) "
                        + "VALUES (?, ?, ?, ?, 'T08_ACCOUNTING', ?, '{}', ?, ?)",
                eventId, organizationId, aggregateType, UUID.randomUUID().toString(), eventType, USER, USER);
    }

    private static int insertProcessedEvent(Connection connection, String organizationId, String eventType)
            throws SQLException {
        return insert(connection, "INSERT INTO processed_events (organization_id, event_id, event_type, "
                        + "source_service, processed_at, created_user, last_updated_user) "
                        + "VALUES (?, ?, ?, 'tema-09-mercado-service', NOW(6), ?, ?)",
                organizationId, UUID.randomUUID().toString(), eventType, USER, USER);
    }

    private static String organization(Connection connection, String sql, String eventId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, eventId);
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        }
    }

    private static int insert(Connection connection, String sql, String... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
                statement.setString(index + 1, values[index]);
            }
            return statement.executeUpdate();
        }
    }

    private static Flyway flyway() {
        return Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .load();
    }

    private static Connection connect() throws SQLException {
        String url = MYSQL.getJdbcUrl();
        String connectionUrl = url + (url.contains("?") ? "&" : "?") + "useAffectedRows=true";
        return DriverManager.getConnection(connectionUrl, MYSQL.getUsername(), MYSQL.getPassword());
    }
}
