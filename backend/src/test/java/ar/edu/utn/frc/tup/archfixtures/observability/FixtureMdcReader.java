package ar.edu.utn.frc.tup.archfixtures.observability;

import org.slf4j.MDC;

/** Una clase que solo lee el requestId, como ErrorApi. */
public class FixtureMdcReader {

    public String requestId() {
        return MDC.get("requestId");
    }
}
