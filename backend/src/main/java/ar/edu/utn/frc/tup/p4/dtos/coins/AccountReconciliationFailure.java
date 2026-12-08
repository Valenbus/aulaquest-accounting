package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.dtos.AccountingResultCode;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

/**
 * One account that could not be verified during a cohort reconciliation pass.
 * Recorded so the rest of the batch keeps running; never stops the whole job.
 * @param accountId account that could not be verified
 * @param code ACCOUNTING_RECONCILIATION_FAILED, which the front translates
 * @param reason short technical reason, taken from the failing exception
 */
public record AccountReconciliationFailure(@JsonProperty("account_id") UUID accountId,
                                           AccountingResultCode code, String reason) {

    /**
     * The failure of one account, with its code.
     * @param accountId account that could not be verified
     * @param reason short technical reason
     * @return the failure
     */
    public static AccountReconciliationFailure of(UUID accountId, String reason) {
        return new AccountReconciliationFailure(accountId, AccountingResultCode.ACCOUNTING_RECONCILIATION_FAILED,
                reason);
    }
}
