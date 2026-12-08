package ar.edu.utn.frc.tup.p4.entity.audit;

/**
 * An entity whose last_updated_user follows every update, not only its
 * creation (plan 8, B25). {@code LastUpdatedUserListener} calls it right
 * before Hibernate writes the update, so the row and its _audit mirror name
 * who made the change.
 */
public interface UpdateAttributed {

    /**
     * Records who makes the update being flushed.
     * @param userId UUID of the person, or the system user when nobody is behind it
     */
    void markUpdatedBy(String userId);
}
