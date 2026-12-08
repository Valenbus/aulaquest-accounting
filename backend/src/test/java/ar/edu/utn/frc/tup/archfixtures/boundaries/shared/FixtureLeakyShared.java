package ar.edu.utn.frc.tup.archfixtures.boundaries.shared;

import ar.edu.utn.frc.tup.archfixtures.boundaries.configs.FixtureConfig;

/** A shared type that depends on configs: what the rule forbids. */
public final class FixtureLeakyShared {
    private FixtureLeakyShared() {
    }

    public static String name() {
        return FixtureConfig.name();
    }
}
