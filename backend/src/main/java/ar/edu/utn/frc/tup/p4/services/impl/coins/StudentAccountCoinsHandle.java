package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import lombok.RequiredArgsConstructor;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Coins view of Persona 1's {@link StudentAccount}. Every read and the balance
 * write go straight to the wrapped handle, so its lock and writability checks
 * still apply; nothing is copied, cached or merged back later.
 */
@RequiredArgsConstructor
final class StudentAccountCoinsHandle implements CoinsAccountHandle {

    /** Handle issued by Persona 1's account access, read-only or locked. */
    private final StudentAccount account;

    @Override
    public UUID getAccountId() {
        return account.getAccountId();
    }

    @Override
    public String getStudentId() {
        return account.getKey().studentId();
    }

    @Override
    public String getCourseCohortId() {
        return account.getKey().courseCohortId();
    }

    @Override
    public boolean isActive() {
        return account.isActive();
    }

    @Override
    public BigDecimal getTotalBalance() {
        return account.getTotalBalance();
    }

    @Override
    public BigDecimal getReservedBalance() {
        return account.getReservedBalance();
    }

    @Override
    public BigDecimal moveBalance(BigDecimal delta) {
        return account.moveBalance(delta);
    }

    @Override
    public boolean wouldUncoverReservedBalance(BigDecimal resultingBalance) {
        return account.wouldUncoverReservedBalance(resultingBalance);
    }


    @Override
    public void requireActive() {
        account.requireActive();
    }

    /**
     * @return the wrapped Persona 1 handle, only for saving it through account access
     */
    StudentAccount delegate() {
        return account;
    }
}
