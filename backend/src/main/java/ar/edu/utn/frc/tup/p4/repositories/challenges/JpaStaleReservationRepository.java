package ar.edu.utn.frc.tup.p4.repositories.challenges;

import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/** Native implementation: one statement over life_holds and the items. */
@Repository
@RequiredArgsConstructor
public class JpaStaleReservationRepository implements StaleReservationRepository {

    // The second branch groups by attempt: its newest RESERVED row sets the age.
    // The turn numbers each organization's attempts, oldest first, and the
    // limit takes them turn by turn: one organization never fills the window.
    /** Candidates older than the cut, shared out between organizations. */
    private static final String OLDER_THAN = "SELECT ranked.account_id, ranked.challenge_id, "
            + "ranked.organization_id FROM ("
            + "SELECT stale.account_id, stale.challenge_id, a.organization_id, "
            + "MIN(stale.reserved_at) AS since, ROW_NUMBER() OVER (PARTITION BY a.organization_id "
            + "ORDER BY MIN(stale.reserved_at), stale.challenge_id) AS turn FROM ("
            + "SELECT h.account_id AS account_id, h.challenge_id AS challenge_id, h.created_datetime AS reserved_at "
            + "FROM life_holds h WHERE h.status = 'PENDING' AND h.created_datetime < :cut "
            + "UNION ALL "
            + "SELECT i.account_id, i.reserved_challenge_id, MAX(t.created_datetime) "
            + "FROM inventory_items i JOIN inventory_item_transitions t ON t.item_id = i.id "
            + "AND t.challenge_id = i.reserved_challenge_id AND t.transition_type = 'RESERVED' "
            + "WHERE i.status = 'RESERVED' AND NOT EXISTS (SELECT 1 FROM life_holds p "
            + "WHERE p.account_id = i.account_id AND p.challenge_id = i.reserved_challenge_id "
            + "AND p.status = 'PENDING') "
            + "GROUP BY i.account_id, i.reserved_challenge_id HAVING MAX(t.created_datetime) < :itemCut"
            + ") stale JOIN student_accounts a ON a.id = stale.account_id "
            + "GROUP BY stale.account_id, stale.challenge_id, a.organization_id"
            + ") ranked ORDER BY ranked.turn, ranked.since, ranked.organization_id, ranked.challenge_id";

    /**
     * Literal UTC text of the cut for the items branch (B28).
     * The cut is a UTC wall-clock time. The holds are written by Hibernate
     * from a LocalDateTime and :cut is bound the same way, so both follow
     * the JVM zone. The transitions are written by NOW(6) in a UTC session,
     * so their cut is this text: a bound LocalDateTime would shift it by
     * the JVM offset.
     */
    private static final DateTimeFormatter ITEM_CUT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS");

    /** Transaction-scoped EntityManager proxy provided by Spring. */
    private final EntityManager entityManager;

    /** {@inheritDoc} */
    @Override
    public List<Candidate> findOlderThan(LocalDateTime cut, int limit, int offset) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager.createNativeQuery(OLDER_THAN)
                .setParameter("cut", cut)
                .setParameter("itemCut", ITEM_CUT_FORMAT.format(cut))
                .setFirstResult(offset)
                .setMaxResults(limit)
                .getResultList();
        return rows.stream()
                .map(row -> new Candidate(UUID.fromString((String) row[0]), (String) row[1], (String) row[2]))
                .toList();
    }
}
