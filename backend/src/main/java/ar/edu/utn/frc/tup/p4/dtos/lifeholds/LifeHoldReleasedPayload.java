package ar.edu.utn.frc.tup.p4.dtos.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * Payload of LIFE_HOLD_RELEASED. No correlationId: nobody requested it.
 * @param lifeHoldId released hold
 * @param studentId external student identifier
 * @param courseId external course identifier
 * @param challengeId challenge the life was reserved for
 * @param status always RELEASED
 * @param releaseReason ACCOUNT_DEACTIVATED, CHALLENGE_ABORTED or STALE_RESERVATION
 * @param releasedAt instant of the release (UTC)
 */
@SuppressWarnings("PMD.CommentSize") // one @param per contract field
public record LifeHoldReleasedPayload(UUID lifeHoldId, String studentId, String courseId, String challengeId,
                                      LifeHoldStatus status, LifeHoldReleaseReason releaseReason,
                                      Instant releasedAt) {
}
