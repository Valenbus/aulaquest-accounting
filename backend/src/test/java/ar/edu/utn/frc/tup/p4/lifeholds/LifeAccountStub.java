package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.support.AccountDouble;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Locked account handle for the life hold tests: the life operations run the real account rules
 * (AccountDouble), and anything a life hold must never do fails.
 */
final class LifeAccountStub implements StudentAccount {
    private static final String NO_COINS = "life holds never touch coins";
    private static final String OPERATIONS_ONLY = "life holds change the account through its operations";

    private final boolean active;
    private final AccountDouble account;
    /** Only a CHALLENGE_FAILED resolution may take a life. */
    private boolean lifeLossAllowed;

    LifeAccountStub(String studentId, String courseId, boolean active, int currentLives, int reservedLives) {
        this.active = active;
        this.account = AccountDouble.withLives(UUID.randomUUID(), new AccountKey(studentId, courseId),
                currentLives, reservedLives, 0);
    }

    /** Lets resolveLifeHold take the reserved life; every other path still fails if it tries. */
    LifeAccountStub allowLifeLoss() {
        lifeLossAllowed = true;
        return this;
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
        return BigDecimal.ZERO;
    }

    @Override
    public BigDecimal getReservedBalance() {
        return BigDecimal.ZERO;
    }

    @Override
    public int getCurrentLives() {
        return account.getCurrentLives();
    }

    @Override
    public int getReservedLives() {
        return account.getReservedLives();
    }

    @Override
    public int getTotalLivesLost() {
        return account.getTotalLivesLost();
    }

    @Override
    public void requireActive() {
        if (!active) {
            throw new AccountInactiveException(getAccountId());
        }
    }

    @Override
    public void reserveLife() {
        account.reserveLife();
    }

    @Override
    public void releaseReservedLife() {
        account.releaseReservedLife();
    }

    @Override
    public void chargeReservedLife() {
        if (!lifeLossAllowed) {
            throw new UnsupportedOperationException("only a failed challenge takes a life");
        }
        account.chargeReservedLife();
    }

    @Override
    public boolean wouldUncoverReservedLives(int quantity) {
        return account.wouldUncoverReservedLives(quantity);
    }

    @Override
    public int creditLives(int requested, int maxLives) {
        throw new UnsupportedOperationException("life holds never credit lives");
    }

    // Only the late closure of #588 takes a free life, outside a hold: like charging, it has to be allowed.
    @Override
    public void debitLives(int quantity) {
        if (!lifeLossAllowed) {
            throw new UnsupportedOperationException("life holds take a life only by charging it");
        }
        account.debitLives(quantity);
    }

    @Override
    public void countLifeLost() {
        if (!lifeLossAllowed) {
            throw new UnsupportedOperationException("life holds count a loss only by charging it");
        }
        account.countLifeLost();
    }

    @Override
    public void restoreLifeLost() {
        throw new UnsupportedOperationException("life holds never give back a loss");
    }

    @Override
    public BigDecimal moveBalance(BigDecimal delta) {
        throw new UnsupportedOperationException(NO_COINS);
    }

    @Override
    public boolean wouldUncoverReservedBalance(BigDecimal resultingBalance) {
        throw new UnsupportedOperationException(NO_COINS);
    }

    @Override
    public void reserveBalance(BigDecimal amount) {
        throw new UnsupportedOperationException(NO_COINS);
    }

    @Override
    public void releaseReservedBalance(BigDecimal amount) {
        throw new UnsupportedOperationException(NO_COINS);
    }

    @Override
    public BigDecimal chargeReservedBalance(BigDecimal amount) {
        throw new UnsupportedOperationException(NO_COINS);
    }

    public void setTotalBalance(BigDecimal amount) {
        throw new UnsupportedOperationException(NO_COINS);
    }

    public void setReservedBalance(BigDecimal amount) {
        throw new UnsupportedOperationException(NO_COINS);
    }

    public void setCurrentLives(int count) {
        throw new UnsupportedOperationException(OPERATIONS_ONLY);
    }

    public void setReservedLives(int count) {
        throw new UnsupportedOperationException(OPERATIONS_ONLY);
    }

    public void setTotalLivesLost(int count) {
        throw new UnsupportedOperationException(OPERATIONS_ONLY);
    }

    @Override
    public void deactivate(AccountDeletionReason reason, Instant deletedAt) {
        throw new UnsupportedOperationException("life holds never deactivate accounts");
    }

    @Override
    public void reactivate(String enrollmentId) {
        throw new UnsupportedOperationException("life holds never reactivate accounts");
    }
}
