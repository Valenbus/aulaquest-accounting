package ar.edu.utn.frc.tup.p4.exceptions.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRejection;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;

/** A whole operation of coins moved by hand was refused and nothing was written. */
public final class CoinGrantRejectedException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /** Why it was refused. */
    private final CoinGrantRejection rejection;

    /**
     * Creates the error.
     * @param cause why it was refused
     */
    public CoinGrantRejectedException(CoinGrantRejection cause) {
        super(cause.errorCode(), cause.message());
        this.rejection = cause;
    }

    /** @return why it was refused */
    public CoinGrantRejection getRejection() {
        return rejection;
    }
}
