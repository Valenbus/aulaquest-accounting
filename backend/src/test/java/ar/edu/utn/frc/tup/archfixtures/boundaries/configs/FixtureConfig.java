package ar.edu.utn.frc.tup.archfixtures.boundaries.configs;

/** Anything outside the shared kernel. */
public final class FixtureConfig {
    public static final String NAME = "config";

    private FixtureConfig() {
    }

    public static String name() {
        return NAME;
    }
}
