package ar.edu.utn.frc.tup.p4.entity.coinholds;

import java.util.Objects;
import java.util.UUID;

/**
 * Account that owns a coin hold, copied from the locked account.
 * External ids are kept so later commands need not resend them.
 * @param accountId internal account primary key
 * @param studentId opaque external student identifier
 * @param courseId opaque external course identifier
 */
public record HoldOwner(UUID accountId, String studentId, String courseId) {

    /** Rejects a missing identifier; length and blank checks belong to the entity. */
    public HoldOwner {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(studentId, "studentId");
        Objects.requireNonNull(courseId, "courseId");
    }
}
