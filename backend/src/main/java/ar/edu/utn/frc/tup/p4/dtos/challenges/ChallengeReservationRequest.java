package ar.edu.utn.frc.tup.p4.dtos.challenges;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * Body of {@code POST .../challenge-reservations}, called by the Challenge Engine
 * (tema-05) to reserve the applicable equipped items and, if the attempt puts a
 * life at stake, the life too, before an attempt starts.
 * <p>{@code challengeType} ({@link ChallengeType}) and {@code contentType}
 * ({@link ContentType}) travel as {@code String} but only those exact values
 * (upper case, no spaces) are accepted; anything else is a 400
 * {@code INVALID_REQUEST}. The regular expressions below must list the enum
 * names; a test keeps them in sync. The endpoint does not route by type, but
 * {@code LIVES} with {@code lifeAtStake} true is a 400 {@code INVALID_REQUEST}.
 * <p>Used today: {@code contentType} (against the row of each item),
 * {@code lifeAtStake}, {@code itemFilter} and {@code isExam}.
 * @param studentId student that owns the attempt (external id from Cursos)
 * @param challengeId challenge being reserved for (external id from Motor)
 * @param challengeType NORMAL/LLM/LIVES; LIVES cannot have life at stake
 * @param contentType THEORETICAL/PRACTICAL; decides which EQUIPPED items apply
 * @param lifeAtStake whether the attempt risks a life (Motor computes it from
 *                    the student's remaining retries); with {@code false} only
 *                    the items are reserved and no life hold is created
 * @param itemFilter optional item policy of the challenge version (see
 *                   {@link ItemFilter}); absent, items are reserved as before
 * @param isExam optional: whether the attempt is an exam. {@code true} keeps
 *               out the items whose {@code usable_in_exams} is {@code false};
 *               {@code false} or absent lets every item of the row in. A non-boolean value or an explicit
 *               {@code null} is a 400
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeReservationRequest(
        @NotBlank @Size(max = ChallengeReservationRequest.ID_MAX_LENGTH) @JsonProperty("student_id") String studentId,
        @NotBlank @Size(max = ChallengeReservationRequest.ID_MAX_LENGTH) @JsonProperty("challenge_id") String challengeId,
        @NotNull @Pattern(regexp = ChallengeReservationRequest.CHALLENGE_TYPE_REGEXP,
                message = "must be NORMAL, LLM or LIVES")
        @JsonProperty("challenge_type") String challengeType,
        @NotNull @Pattern(regexp = ChallengeReservationRequest.CONTENT_TYPE_REGEXP,
                message = "must be THEORETICAL or PRACTICAL")
        @JsonProperty("content_type") String contentType,
        @NotNull @JsonProperty("life_at_stake")
        @JsonDeserialize(using = StrictBooleanDeserializer.class) Boolean lifeAtStake,
        @Valid @JsonProperty("item_filter") ItemFilter itemFilter,
        @JsonProperty("is_exam")
        @JsonDeserialize(using = OptionalStrictBooleanDeserializer.class) Boolean isExam) {

    /** Width of the CHAR(36) columns that store the student and challenge ids. */
    public static final int ID_MAX_LENGTH = 36;
    /** Names of {@link ChallengeType}; blank fails here, so no {@code @NotBlank}. */
    public static final String CHALLENGE_TYPE_REGEXP = "NORMAL|LLM|LIVES";
    /** Names of {@link ContentType}; blank fails here, so no {@code @NotBlank}. */
    public static final String CONTENT_TYPE_REGEXP = "THEORETICAL|PRACTICAL";
}
