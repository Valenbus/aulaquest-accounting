package ar.edu.utn.frc.tup.p4.exceptions;

import java.io.Serial;

/**
 * Every place for teacher and admin reads stayed taken for the whole permit
 * wait (SCALE-04, #528). Nothing ran and nothing was written: the caller
 * retries after Retry-After.
 */
public final class AnalyticReadBusyException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception with a fixed message: the cause is always the same.
     */
    public AnalyticReadBusyException() {
        super("Every place for teacher and admin reads is taken");
    }
}
