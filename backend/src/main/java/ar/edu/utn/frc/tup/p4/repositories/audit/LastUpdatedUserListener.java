package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.configs.GatewayActor;
import ar.edu.utn.frc.tup.p4.configs.GatewayActors;
import ar.edu.utn.frc.tup.p4.entity.audit.UpdateAttributed;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import jakarta.persistence.PreUpdate;
import lombok.NoArgsConstructor;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Sets last_updated_user on every update of an {@link UpdateAttributed}
 * entity (plan 8, B25): the person of the request when there is one, and the
 * system user otherwise (a Kafka consumer, a job or another service), the
 * provisional value of SystemActor. It runs on the flush, so it covers the
 * accounts saved with saveLocked and the inventory items written by dirty
 * checking without touching the services that change them.
 */
@NoArgsConstructor
public class LastUpdatedUserListener {

    /** The X-User-Id GatewayIdentityFilter accepts. */
    private static final Pattern UUID_SHAPE = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    /**
     * Attributes the update about to be written.
     * @param entity the entity being updated
     */
    @PreUpdate
    void beforeUpdate(Object entity) {
        if (entity instanceof UpdateAttributed attributed) {
            attributed.markUpdatedBy(currentUserId());
        }
    }

    /**
     * Who is behind the work on this thread.
     * @return the UUID of the authenticated person, or the system user
     */
    static String currentUserId() {
        // PAT-04: the one reading of the identity; a service is never a person.
        return GatewayActors.current()
                .filter(GatewayActor::isPerson)
                .map(GatewayActor::subject)
                .filter(subject -> UUID_SHAPE.matcher(subject).matches())
                .map(subject -> UUID.fromString(subject).toString())
                .orElseGet(SystemActor::systemUserId);
    }
}
