package ar.edu.utn.frc.tup.p4.exceptions.coins;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;

/** A chest attempt was already used with another student, course or amount. */
public final class ChestAttemptConflictException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /** Creates the error; the message never says whose the attempt was. */
    public ChestAttemptConflictException() {
        super(ApiErrorCode.CHEST_ATTEMPT_CONFLICT, "The attempt was already used with other data");
    }
}
