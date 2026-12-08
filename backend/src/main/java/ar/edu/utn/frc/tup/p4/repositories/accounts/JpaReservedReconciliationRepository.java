package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.ReservedSnapshot;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/** Native queries of the reserved diagnostic; each is one statement, so one snapshot. */
@Repository
@RequiredArgsConstructor
public class JpaReservedReconciliationRepository implements ReservedReconciliationRepository {

    // The derived table and the account row are read by the same statement: a hold that moved
    // and its reserved counter commit together, so this never sees one without the other.
    private static final String COINS = "SELECT a.id, a.organization_id, a.student_id, a.course_cohort_id, "
            + "a.reserved_balance, "
            + "COALESCE(h.pending, 0), a.total_balance "
            + "FROM student_accounts a "
            + "LEFT JOIN (SELECT account_id, SUM(amount) AS pending FROM coin_holds "
            + "WHERE status = 'PENDING' GROUP BY account_id) h ON h.account_id = a.id "
            + "WHERE a.reserved_balance <> COALESCE(h.pending, 0) "
            + "OR (a.reserved_balance > 0 AND a.reserved_balance > a.total_balance) "
            + "ORDER BY a.id";

    // A life hold reserves exactly one life (chk_life_holds_quantity_one); SUM keeps it right anyway.
    private static final String LIVES = "SELECT a.id, a.organization_id, a.student_id, a.course_cohort_id, "
            + "a.reserved_lives, "
            + "COALESCE(h.pending, 0), a.current_lives "
            + "FROM student_accounts a "
            + "LEFT JOIN (SELECT account_id, SUM(quantity) AS pending FROM life_holds "
            + "WHERE status = 'PENDING' GROUP BY account_id) h ON h.account_id = a.id "
            + "WHERE a.reserved_lives <> COALESCE(h.pending, 0) "
            + "ORDER BY a.id";

    // Columns of both queries, in SELECT order.
    private static final int ACCOUNT_ID = 0;
    private static final int ORGANIZATION_ID = 1;
    private static final int STUDENT_ID = 2;
    private static final int COURSE_COHORT_ID = 3;
    private static final int RESERVED = 4;
    private static final int PENDING_HOLDS = 5;
    private static final int TOTAL = 6;

    /** Transaction-scoped EntityManager proxy provided by Spring. */
    private final EntityManager entityManager;

    /** {@inheritDoc} */
    @Override
    public List<ReservedSnapshot> findCoinDiscrepancies(int limit) {
        return query(COINS, limit);
    }

    /** {@inheritDoc} */
    @Override
    public List<ReservedSnapshot> findLifeDiscrepancies(int limit) {
        return query(LIVES, limit);
    }

    @SuppressWarnings("unchecked") // a native query without a result class answers rows as Object[]
    private List<ReservedSnapshot> query(String sql, int limit) {
        List<Object[]> rows = entityManager.createNativeQuery(sql).setMaxResults(limit).getResultList();
        return rows.stream().map(JpaReservedReconciliationRepository::snapshot).toList();
    }

    private static ReservedSnapshot snapshot(Object... row) {
        return new ReservedSnapshot(String.valueOf(row[ACCOUNT_ID]),
                String.valueOf(row[ORGANIZATION_ID]), String.valueOf(row[STUDENT_ID]),
                String.valueOf(row[COURSE_COHORT_ID]), decimal(row[RESERVED]), decimal(row[PENDING_HOLDS]),
                decimal(row[TOTAL]));
    }

    // MySQL answers DECIMAL, INT or a DECIMAL sum depending on the column: read all of them alike.
    private static BigDecimal decimal(Object value) {
        return value instanceof BigDecimal decimal ? decimal : new BigDecimal(value.toString());
    }
}
