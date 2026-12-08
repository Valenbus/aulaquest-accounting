package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailEntryView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * The paging arguments the audit trail reader sends to the database. The reader multiplies page by
 * size as an int, so these tests look at the LIMIT and OFFSET it asks for, not at a real database.
 */
class JdbcAuditEntryReaderPagingTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final JdbcAuditEntryReader reader = new JdbcAuditEntryReader(jdbc);

    @ParameterizedTest
    @CsvSource({"0,20,20,0", "1,20,20,20", "3,20,20,60", "0,1,1,0", "7,100,100,700", "1000,100,100,100000"})
    void thePageAndSizeBecomeALimitAndAnOffset(int page, int size, long limit, long offset) {
        reader.findAccountPage(ACCOUNT, null, null, page, size);

        Object[] arguments = argumentsOfTheQuery();
        assertEquals(limit, ((Number) arguments[arguments.length - 2]).longValue());
        assertEquals(offset, ((Number) arguments[arguments.length - 1]).longValue());
    }

    @Test
    void theQueryOrdersNewestFirstAndBreaksTiesById() {
        reader.findAccountPage(ACCOUNT, null, null, 0, 20);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), anyRowMapper(), any(Object[].class));
        assertTrue(sql.getValue().contains("ORDER BY created_datetime DESC, id DESC LIMIT ? OFFSET ?"));
    }

    /**
     * Since B14 of the 2026-11-04 audit AuditTrailQuery accepts a page past any row, so a huge page
     * reaches the reader. It widens page * size to a long: the OFFSET is never negative and MySQL
     * answers an empty page.
     */
    @ParameterizedTest
    @CsvSource({"2147483647,2", "21474837,100", "1073741824,2", "2147483647,100"})
    void aHugePageNumberNeverSendsANegativeOffset(int page, int size) {
        try {
            reader.findAccountPage(ACCOUNT, null, null, page, size);
        } catch (RuntimeException ignored) {
            verify(jdbc, never()).query(anyString(), anyRowMapper(), any(Object[].class));
            return;
        }

        Object[] arguments = argumentsOfTheQuery();
        long offset = ((Number) arguments[arguments.length - 1]).longValue();
        assertTrue(offset >= 0, "page=" + page + " size=" + size + " asked for OFFSET " + offset);
    }

    private Object[] argumentsOfTheQuery() {
        ArgumentCaptor<Object[]> captured = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(anyString(), anyRowMapper(), captured.capture());
        return captured.getValue();
    }

    @SuppressWarnings("unchecked")
    private static RowMapper<AuditTrailEntryView> anyRowMapper() {
        return any(RowMapper.class);
    }
}
