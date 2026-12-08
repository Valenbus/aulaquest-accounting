package ar.edu.utn.frc.tup.p4.exceptions.coins;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;

/** A chest reward above the limit of one reward or of the balance. */
public final class ChestRewardRejectedException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the error.
     * @param cause CHEST_REWARD_AMOUNT_TOO_LARGE or CHEST_REWARD_BALANCE_OVERFLOW
     * @param message English text, without amounts of the account
     */
    public ChestRewardRejectedException(ApiErrorCode cause, String message) {
        super(cause, message);
    }
}
