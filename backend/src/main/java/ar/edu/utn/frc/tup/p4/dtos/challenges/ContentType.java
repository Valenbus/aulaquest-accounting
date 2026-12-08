package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * Content type of a challenge, as Motor sends it in {@code content_type} when
 * it reserves. It decides which equipped items apply
 * ({@code PRACTICAL_ONLY}/{@code THEORETICAL_ONLY}). Not the same as
 * {@link ChallengeType}.
 */
public enum ContentType {
    /** Theoretical content. */
    THEORETICAL,
    /** Practical content. */
    PRACTICAL
}
