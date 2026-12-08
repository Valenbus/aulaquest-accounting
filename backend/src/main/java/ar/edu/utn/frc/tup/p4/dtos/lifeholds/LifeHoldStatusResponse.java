package ar.edu.utn.frc.tup.p4.dtos.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

/**
 * State of one life hold for Motor's contingency lookup; no account or student id.
 * @param lifeHoldId hold identifier
 * @param challengeId challenge the life was reserved for
 * @param status PENDING, COMMITTED or RELEASED
 * @param releaseReason why it was released; null unless RELEASED
 */
public record LifeHoldStatusResponse(
        @JsonProperty("life_hold_id") UUID lifeHoldId,
        @JsonProperty("challenge_id") String challengeId,
        LifeHoldStatus status,
        @JsonProperty("release_reason") LifeHoldReleaseReason releaseReason) {
}
