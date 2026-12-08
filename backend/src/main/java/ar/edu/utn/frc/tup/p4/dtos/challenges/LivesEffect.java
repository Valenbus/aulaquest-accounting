package ar.edu.utn.frc.tup.p4.dtos.challenges;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Life block of the attempt effect; values are null unless CONFIRMED.
 *
 * @param status knowledge of the block
 * @param netLifeDelta net lives
 * @param lifeReason current reason
 * @param initialLifeDelta lives at closure
 * @param initialLifeReason reason at closure
 * @param lastLifeDelta lives of the last operation
 */
@SuppressWarnings("PMD.CommentSize")
public record LivesEffect(
        EffectStatus status,
        @JsonProperty("net_life_delta") Integer netLifeDelta,
        @JsonProperty("life_reason") ChallengeLifeOutcomeReason lifeReason,
        @JsonProperty("initial_life_delta") Integer initialLifeDelta,
        @JsonProperty("initial_life_reason") ChallengeLifeOutcomeReason initialLifeReason,
        @JsonProperty("last_life_delta") Integer lastLifeDelta) {

    /**
     * Block with the status and no values.
     * @param status PENDING or UNKNOWN
     * @return empty block
     */
    public static LivesEffect without(EffectStatus status) {
        return new LivesEffect(status, null, null, null, null, null);
    }
}
