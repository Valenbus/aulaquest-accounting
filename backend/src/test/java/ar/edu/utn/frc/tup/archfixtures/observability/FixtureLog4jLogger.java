package ar.edu.utn.frc.tup.archfixtures.observability;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Una clase que loguea con la API de Log4j y no con SLF4J. */
public class FixtureLog4jLogger {

    private static final Logger LOG = LogManager.getLogger(FixtureLog4jLogger.class);

    public void run() {
        LOG.info("running");
    }
}
