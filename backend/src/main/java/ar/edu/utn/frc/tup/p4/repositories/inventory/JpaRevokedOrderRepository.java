package ar.edu.utn.frc.tup.p4.repositories.inventory;

import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/**
 * {@link RevokedOrderRepository} over native statements. The insert is one statement
 * ({@code ON DUPLICATE KEY UPDATE id = id}): querying before inserting would race between
 * threads, and a duplicate must change nothing.
 */
@Repository
@RequiredArgsConstructor
@SuppressWarnings("PMD.CommentSize")
public class JpaRevokedOrderRepository implements RevokedOrderRepository {

    /** Account parameter of the statements. */
    private static final String ACCOUNT = "account";
    /** Order parameter of the statements. */
    private static final String ORDER = "order";

    /** Transaction-scoped EntityManager proxy provided by Spring. */
    private final EntityManager entityManager;

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean registerIfAbsent(UUID accountId, String orderId, String revokeReason, String eventId) {
        int inserted = entityManager.createNativeQuery("INSERT INTO revoked_orders ("
                        + "id, account_id, order_id, revoke_reason, event_id, "
                        + "created_user, created_datetime, last_updated_user, last_updated_datetime, is_active) "
                        + "VALUES (:id, :account, :order, :reason, :event, "
                        + "'" + SystemActor.SYSTEM_USER_ID + "', NOW(6), "
                        + "'" + SystemActor.SYSTEM_USER_ID + "', NOW(6), TRUE) "
                        + "ON DUPLICATE KEY UPDATE id = id")
                .setParameter("id", UUID.randomUUID().toString())
                .setParameter(ACCOUNT, accountId.toString())
                .setParameter(ORDER, orderId)
                .setParameter("reason", revokeReason)
                .setParameter("event", eventId)
                .executeUpdate();
        return inserted == 1;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean isRevoked(UUID accountId, String orderId) {
        // Locking read (FOR SHARE): under REPEATABLE READ a plain read would answer from the
        // snapshot of the transaction and could miss a revocation committed while it waited
        // for the account lock. Same reading as challenge_settlements.
        return !entityManager.createNativeQuery("SELECT id FROM revoked_orders "
                        + "WHERE account_id = :account AND order_id = :order FOR SHARE")
                .setParameter(ACCOUNT, accountId.toString())
                .setParameter(ORDER, orderId)
                .getResultList().isEmpty();
    }
}
