package ar.edu.utn.frc.tup.p4.dtos.accounts;

/**
 * Coherent effective PAR-12 snapshot; its version is Courses' configuration_revision (0 when Courses sends none).
 * @param version effective version
 * @param initialLives initial lives for a new account
 * @param maxLives effective maximum lives
 */
public record LifeParameters(long version, int initialLives, int maxLives) {

    /**
     * Validates a snapshot, without applying a parameter update.
     * @param version nonnegative version (proposal pending BackOffice contract)
     * @param initialLives nonnegative initial lives
     * @param maxLives nonnegative maximum, at least initialLives
     */
    public LifeParameters {
        if (version < 0 || initialLives < 0 || maxLives < initialLives) {
            throw new IllegalArgumentException("Invalid PAR-12 snapshot");
        }
    }
}
