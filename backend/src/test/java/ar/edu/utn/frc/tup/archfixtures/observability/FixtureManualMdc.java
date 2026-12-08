package ar.edu.utn.frc.tup.archfixtures.observability;

import org.slf4j.MDC;

/** Un handler que pone la traza en el MDC a mano. */
public class FixtureManualMdc {

    public void handle(String traceId) {
        MDC.put("traceId", traceId);
    }
}
