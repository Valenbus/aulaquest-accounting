package ar.edu.utn.frc.tup.archfixtures.boundaries.repositories.messaging;

/** The shared messaging repository. */
public interface FixtureIdempotencyRepository {
    /** @return 1 when registered */
    int register();
}
