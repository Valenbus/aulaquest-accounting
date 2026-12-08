package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.support.AccountDouble;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Locked account handle for the coin hold tests: the coin operations run the real account rules
 * (AccountDouble), and anything a coin hold must never do fails.
 */
final class StudentAccountStub implements StudentAccount {
    private static final String NO_LIVES = "coin holds never touch lives";
    private static final String OPERATIONS_ONLY = "coin holds change the account through its operations";

    private final boolean active;
    private final AccountDouble account;

    @SuppressWarnings("deprecation") // the starting balance, set once before the test runs
    StudentAccountStub(String studentId, String courseId, boolean active, String total, String reserved) {
        this.active = active;
        this.account = AccountDouble.withLives(UUID.randomUUID(), new AccountKey(studentId, courseId), 0, 0, 0);
        account.setTotalBalance(new BigDecimal(total));
        account.setReservedBalance(new BigDecimal(reserved));
    }

    @Override
    public UUID getAccountId() {
        return account.getAccountId();
    }

    @Override
    public AccountKey getKey() {
        return account.getKey();
    }

    @Override
    public String getOrganizationId() {
        return account.getOrganizationId();
    }

    @Override
    public String getEnrollmentId() {
        return account.getEnrollmentId();
    }

    @Override
    public boolean isActive() {
        return active;
    }

    @Override
    public AccountDeletionReason getDeletionReason() {
        return null;
    }

    @Override
    public Instant getDeletedDatetime() {
        return null;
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
    public int getCurrentLives() {
        return 0;
    }

    @Override
    public int getReservedLives() {
        return 0;
    }

    @Override
    public int getTotalLivesLost() {
        return 0;
    }

    @Override
    public void requireActive() {
        if (!active) {
            throw new AccountInactiveException(getAccountId());
        }
    }

    @Override
    public void reserveBalance(BigDecimal amount) {
        account.reserveBalance(amount);
    }

    @Override
    public void releaseReservedBalance(BigDecimal amount) {
        account.releaseReservedBalance(amount);
    }

    @Override
    public BigDecimal chargeReservedBalance(BigDecimal amount) {
        return account.chargeReservedBalance(amount);
    }

    @Override
    public boolean wouldUncoverReservedBalance(BigDecimal resultingBalance) {
        return account.wouldUncoverReservedBalance(resultingBalance);
    }

    @Override
    public BigDecimal moveBalance(BigDecimal delta) {
        throw new UnsupportedOperationException("coin holds move the total only by charging a hold");
    }

    @Override
    public int creditLives(int requested, int maxLives) {
        throw new UnsupportedOperationException(NO_LIVES);
    }

    @Override
    public void debitLives(int quantity) {
        throw new UnsupportedOperationException(NO_LIVES);
    }

    @Override
    public boolean wouldUncoverReservedLives(int quantity) {
        throw new UnsupportedOperationException(NO_LIVES);
    }

    @Override
    public void reserveLife() {
        throw new UnsupportedOperationException(NO_LIVES);
    }

    @Override
    public void releaseReservedLife() {
        throw new UnsupportedOperationException(NO_LIVES);
    }

    @Override
    public void chargeReservedLife() {
        throw new UnsupportedOperationException(NO_LIVES);
    }

    @Override
    public void countLifeLost() {
        throw new UnsupportedOperationException(NO_LIVES);
    }

    @Override
    public void restoreLifeLost() {
        throw new UnsupportedOperationException(NO_LIVES);
    }

    public void setTotalBalance(BigDecimal amount) {
        throw new UnsupportedOperationException(OPERATIONS_ONLY);
    }

    public void setReservedBalance(BigDecimal amount) {
        throw new UnsupportedOperationException(OPERATIONS_ONLY);
    }

    public void setCurrentLives(int count) {
        throw new UnsupportedOperationException(NO_LIVES);
    }

    public void setReservedLives(int count) {
        throw new UnsupportedOperationException(NO_LIVES);
    }

    public void setTotalLivesLost(int count) {
        throw new UnsupportedOperationException(NO_LIVES);
    }

    @Override
    public void deactivate(AccountDeletionReason reason, Instant deletedAt) {
        throw new UnsupportedOperationException("coin holds never deactivate accounts");
    }

    @Override
    public void reactivate(String enrollmentId) {
        throw new UnsupportedOperationException("coin holds never reactivate accounts");
    }
}
