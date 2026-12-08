package ar.edu.utn.frc.tup.archfixtures.boundaries;

/** A reader of another team's payload outside listeners: what the rule forbids. */
public final class FixtureCommandParser {
    private FixtureCommandParser() {
    }

    public static boolean parse(String payload) {
        return payload != null;
    }
}
