package ar.edu.utn.frc.tup.archfixtures.observability;

import java.util.logging.Logger;

/** Una clase que loguea con java.util.logging y no con SLF4J. */
public class FixtureJulLogger {

    private static final Logger LOG = Logger.getLogger(FixtureJulLogger.class.getName());

    public void run() {
        LOG.info("running");
    }
}
