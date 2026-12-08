package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * What a settled attempt costs or gives today besides coins: the state that a
 * rectification moves. Kept after every revision, deduced from the closure before.
 * @param lifeLost the attempt cost the student a life, still in force
 * @param shieldSpent a shield has a charge spent for the attempt
 * @param lifeRecovered a recovery won a life; at the maximum it won none
 */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public record AttemptState(boolean lifeLost, boolean shieldSpent, boolean lifeRecovered) {

    /** An attempt that cost nothing and gave nothing. */
    public static final AttemptState NONE = new AttemptState(false, false, false);
}
