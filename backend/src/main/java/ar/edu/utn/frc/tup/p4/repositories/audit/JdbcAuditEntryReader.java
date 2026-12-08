package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailEntryView;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Reads audit_entries with plain JDBC, the same as JdbcAuditEntryStore writes
 * it. The session runs in UTC (MysqlConnectionConfig), so created_datetime is
 * UTC. The order is created_datetime and then id, so a page is stable even
 * when two lines share the same instant.
 */
@Repository
@ConditionalOnProperty(name = "app.audit.query.enabled", havingValue = "true")
public class JdbcAuditEntryReader implements AuditEntryReader {

    /** Columns of the view, in one place for the page query. */
    private static final String COLUMNS = "id, action, actor_type, actor, actor_role, reference, result, reason, "
            + "details, trace_id, request_id, created_datetime";

    /** Reads the details back; MySQL does not keep their key order. */
    private static final ObjectMapper DETAILS_MAPPER = new ObjectMapper();

    /** Type of the details map. */
    private static final TypeReference<Map<String, String>> DETAILS_TYPE = new TypeReference<>() {
    };

    /** Room for the longest WHERE, so the builder does not grow. */
    private static final int WHERE_CAPACITY = 96;

    /** Plain JDBC access. */
    private final JdbcTemplate jdbc;

    /**
     * Builds the reader.
     * @param jdbcTemplate JDBC access
     */
    public JdbcAuditEntryReader(JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbcTemplate;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<AuditTrailEntryView> findAccountPage(UUID accountId, ZonedDateTime from, ZonedDateTime to,
                                                     int page, int size) {
        List<Object> arguments = new ArrayList<>();
        String sql = "SELECT " + COLUMNS + " FROM audit_entries" + accountWindow(accountId, from, to, arguments)
                + " ORDER BY created_datetime DESC, id DESC LIMIT ? OFFSET ?";
        arguments.add(size);
        arguments.add((long) page * size);
        return jdbc.query(sql, (row, number) -> view(row), arguments.toArray());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public long countAccountEntries(UUID accountId, ZonedDateTime from, ZonedDateTime to) {
        List<Object> arguments = new ArrayList<>();
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM audit_entries"
                + accountWindow(accountId, from, to, arguments), Long.class, arguments.toArray());
        return total == null ? 0L : total;
    }

    // The WHERE of both queries; it adds its arguments in the same order.
    private static String accountWindow(UUID accountId, ZonedDateTime from, ZonedDateTime to,
                                        List<Object> arguments) {
        StringBuilder where = new StringBuilder(WHERE_CAPACITY).append(" WHERE account_id = ?");
        arguments.add(accountId.toString());
        if (from != null) {
            where.append(" AND created_datetime >= ?");
            arguments.add(utc(from));
        }
        if (to != null) {
            where.append(" AND created_datetime < ?");
            arguments.add(utc(to));
        }
        return where.toString();
    }

    private static LocalDateTime utc(ZonedDateTime instant) {
        return instant.withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    private static AuditTrailEntryView view(ResultSet row) throws SQLException {
        return new AuditTrailEntryView(UUID.fromString(row.getString("id")), row.getString("action"),
                AuditActor.Type.valueOf(row.getString("actor_type")), row.getString("actor"),
                row.getString("actor_role"), row.getString("reference"),
                AuditResult.valueOf(row.getString("result")), row.getString("reason"),
                details(row.getString("details")), row.getString("trace_id"), row.getString("request_id"),
                row.getObject("created_datetime", LocalDateTime.class).atZone(ZoneOffset.UTC));
    }

    private static Map<String, String> details(String json) {
        try {
            return DETAILS_MAPPER.readValue(json, DETAILS_TYPE);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Audit details are not a JSON object", failure);
        }
    }
}
