package ar.edu.utn.frc.tup.p4.exceptions.accounts;

import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;

/** The student is enrolled, but the asynchronous account creation has not completed. */
public final class AccountNotYetProvisionedException extends BusinessException {
    private static final long serialVersionUID = 1L;

    public AccountNotYetProvisionedException() {
        super(ApiErrorCode.ACCOUNT_NOT_YET_PROVISIONED, "Account is being provisioned");
    }
}
