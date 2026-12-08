package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEntry;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEntryStore;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.SQLException;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Writes the audit lines into audit_entries with plain JDBC. Not with Spring
 * Data: a failed statement there goes through a transactional proxy and marks
 * the caller's transaction rollback-only, and auditing must never break the
 * caller. A failed JDBC insert only fails that statement; AuditLogger catches
 * it. No FK to student_accounts, so an insert apart never waits on the
 * locked account; those rows use a pool of their own (B27, see the field).
 */
@Repository
@ConditionalOnProperty(name = "app.audit.store.enabled", havingValue = "true")
public class JdbcAuditEntryStore implements AuditEntryStore, DisposableBean {

    /** Name of the pool of the rows written apart, in its logs and metrics. */
    static final String APART_POOL_NAME = "accounting-audit";

    /** One statement for both ways of writing. */
    private static final String INSERT_STATEMENT = "INSERT INTO audit_entries ("
            + "id, organization_id, action, actor_type, actor, actor_role, account_id, reference, result, "
            + "reason, details, trace_id, request_id, created_user, created_datetime, last_updated_user, "
            + "last_updated_datetime, is_active) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(6), ?, NOW(6), TRUE)";

    /** Shape of a UUID, the only value that fits account_id and created_user. */
    private static final Pattern UUID_SHAPE =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /**
     * Writes the details as a JSON object. Its own mapper: the shared one is
     * the Kafka one, and the detail keys stay as AuditLogger wrote them.
     */
    private static final ObjectMapper DETAILS_MAPPER = new ObjectMapper();

    /** Joins the transaction bound to the thread, if any. */
    private final JdbcTemplate jdbc;

    // B27: whoever writes a row apart still holds its main connection (Spring
    // runs afterCommit before releasing it), so a full main pool lost the row.
    /** Pool of the rows written apart, never the main one. */
    private final HikariDataSource apartPool;

    /** Writes each row apart in autocommit: one statement, its own transaction. */
    private final JdbcTemplate apart;

    /**
     * Builds the store.
     * @param jdbcTemplate JDBC access that joins the current transaction
     * @param dataSource main pool, whose connection settings the pool apart copies
     * @param poolSize connections of the pool apart
     * @param connectionTimeout milliseconds an insert apart waits for a connection
     */
    public JdbcAuditEntryStore(JdbcTemplate jdbcTemplate, DataSource dataSource,
                               @Value("${app.audit.store.apart-pool-size:3}") int poolSize,
                               @Value("${app.audit.store.apart-connection-timeout:3000}") long connectionTimeout) {
        this.jdbc = jdbcTemplate;
        this.apartPool = newApartPool(dataSource, poolSize, connectionTimeout);
        this.apart = new JdbcTemplate(apartPool);
    }

    /**
     * {@inheritDoc}
     */
    // A lost deadlock is the exception: InnoDB rolls back the whole caller
    // transaction, so AuditLogger rethrows it (#516, OBS-05).
    @Override
    public void insert(AuditEntry entry) {
        jdbc.update(INSERT_STATEMENT, arguments(entry));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void insertApart(AuditEntry entry) {
        apart.update(INSERT_STATEMENT, arguments(entry));
    }

    /** Closes the pool apart with the context. */
    @Override
    public void destroy() {
        apartPool.close();
    }

    // Same database, user and connection properties as the main pool (the URL
    // carries useAffectedRows and the UTC session), with its own size.
    private static HikariDataSource newApartPool(DataSource dataSource, int poolSize, long connectionTimeout) {
        // Only its settings are read: Spring owns and closes the main pool.
        HikariConfig main;
        try {
            main = dataSource.unwrap(HikariDataSource.class);
        } catch (SQLException notHikari) {
            throw new IllegalStateException("The audit pool copies the main Hikari pool, and there is none",
                    notHikari);
        }
        HikariConfig config = new HikariConfig();
        main.copyStateTo(config);
        config.setPoolName(APART_POOL_NAME);
        config.setMaximumPoolSize(poolSize);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(connectionTimeout);
        config.setAutoCommit(true);
        config.setReadOnly(false);
        // Saving a line never breaks the flow: neither does the startup.
        // The first connection opens when needed.
        config.setInitializationFailTimeout(-1);
        return new HikariDataSource(config);
    }

    private static Object[] arguments(AuditEntry entry) {
        String createdBy = entry.actorType() == AuditActor.Type.USER && isUuid(entry.actor())
                ? entry.actor() : SystemActor.SYSTEM_USER_ID;
        // The organization of the work that wrote the line; none for a line of
        // the system (decision P5).
        return new Object[] {UUID.randomUUID().toString(), entry.organizationId(),
            entry.action(), entry.actorType().name(),
            entry.actor(), entry.role(), isUuid(entry.accountId()) ? entry.accountId() : null,
            entry.reference(), entry.result().name(), entry.reason(), detailsJson(entry), entry.traceId(),
            entry.requestId(), createdBy, createdBy};
    }

    private static boolean isUuid(String value) {
        return value != null && UUID_SHAPE.matcher(value).matches();
    }

    private static String detailsJson(AuditEntry entry) {
        try {
            return DETAILS_MAPPER.writeValueAsString(entry.details());
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Audit details could not be written as JSON", failure);
        }
    }
}
