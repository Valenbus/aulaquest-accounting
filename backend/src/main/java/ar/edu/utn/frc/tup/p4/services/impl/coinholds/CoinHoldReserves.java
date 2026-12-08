package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;

/**
 * The check a hold makes before it reserves or charges coins, and the way a
 * PENDING hold leaves reservedBalance. The arithmetic is the account's own
 * (StudentAccount.reserveBalance, releaseReservedBalance and
 * chargeReservedBalance, #517); this class only names the hold.
 */
@Slf4j
final class CoinHoldReserves {

    private CoinHoldReserves() {
    }

    // A negative totalBalance with nothing reserved is valid: a coins reversal
    // without PENDING holds can leave it there, and the available-balance check
    // rejects the purchase as a plain business answer (#516, HOLD-02).
    /**
     * Stops when a positive reservedBalance exceeds totalBalance: a broken
     * invariant, logged and stopped, never adjusted. Thrown as the exception of
     * a debit that leaves the balance negative, so Market gets the same answer.
     * @param account locked account
     */
    static void requireWithinTotal(StudentAccount account) {
        BigDecimal reserved = account.getReservedBalance();
        if (reserved.signum() > 0 && reserved.compareTo(account.getTotalBalance()) > 0) {
            log.error("CRITICAL: reservedBalance {} of account {} exceeds its totalBalance {}",
                    account.getReservedBalance(), account.getAccountId(), account.getTotalBalance());
            throw new NegativeBalanceDebitException("reservedBalance exceeds totalBalance");
        }
    }

    /**
     * Releases the hold amount from reservedBalance (release, expiration,
     * deactivation).
     * @param account locked account that owns the hold
     * @param hold locked PENDING hold
     */
    static void release(StudentAccount account, CoinHoldEntity hold) {
        try {
            account.releaseReservedBalance(hold.getAmount());
        } catch (IllegalStateException uncovered) {
            logUncovered(account, hold);
            throw uncovered;
        }
    }

    /**
     * Charges the hold amount: reservedBalance and totalBalance go down
     * together (confirm and the collective goal charge).
     * @param account locked account that owns the hold
     * @param hold locked PENDING hold
     */
    static void charge(StudentAccount account, CoinHoldEntity hold) {
        try {
            account.chargeReservedBalance(hold.getAmount());
        } catch (IllegalStateException uncovered) {
            logUncovered(account, hold);
            throw uncovered;
        }
    }

    // The account already wrote the CRITICAL line (and the metric counted it):
    // this one, without the prefix, only says which hold it was (#564 review).
    private static void logUncovered(StudentAccount account, CoinHoldEntity hold) {
        log.error("PENDING coin hold {} of {} could not leave reservedBalance {} of account {}",
                hold.getId(), hold.getAmount(), account.getReservedBalance(), account.getAccountId());
    }
}
