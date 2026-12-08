package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Locked account handle for unit tests, backed by a real StudentAccountEntity: every domain
 * operation runs the entity's own rules (#517), so a test asserts the values it leaves instead of
 * the setters a service called.
 */
@SuppressWarnings("deprecation") // the setters stay part of the port until #517 removes them
public final class AccountDouble implements StudentAccount {

    private final UUID accountId;
    private final StudentAccountEntity entity;

    private AccountDouble(UUID accountId, AccountKey key) {
        this.accountId = accountId;
        this.entity = StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, key, "enrollment",
                "creator");
    }

    /**
     * An active account with the given life counters and no coins.
     * @param accountId identifier the handle reports
     * @param key student and cohort
     * @param currentLives current lives
     * @param reservedLives reserved lives
     * @param totalLivesLost lives lost so far
     * @return the double
     */
    public static AccountDouble withLives(UUID accountId, AccountKey key, int currentLives, int reservedLives,
                                          int totalLivesLost) {
        AccountDouble account = new AccountDouble(accountId, key);
        account.entity.setCurrentLives(currentLives);
        account.entity.setReservedLives(reservedLives);
        account.entity.setTotalLivesLost(totalLivesLost);
        return account;
    }

    /**
     * Deactivates the account, as an unenrollment would.
     * @return this double
     */
    public AccountDouble inactive() {
        entity.setReservedLives(0);
        entity.setReservedBalance(BigDecimal.ZERO);
        entity.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.now());
        return this;
    }

    @Override
    public UUID getAccountId() {
        return accountId;
    }

    @Override
    public AccountKey getKey() {
        return new AccountKey(entity.getStudentId(), entity.getCourseCohortId());
    }

    @Override
    public String getOrganizationId() {
        return entity.getOrganizationId();
    }

    @Override
    public String getEnrollmentId() {
        return entity.getEnrollmentId();
    }

    @Override
    public boolean isActive() {
        return entity.isActive();
    }

    @Override
    public AccountDeletionReason getDeletionReason() {
        return entity.getDeletionReason();
    }

    @Override
    public Instant getDeletedDatetime() {
        return entity.getDeletedDatetime();
    }

    @Override
    public BigDecimal getTotalBalance() {
        return entity.getTotalBalance();
    }

    @Override
    public BigDecimal getReservedBalance() {
        return entity.getReservedBalance();
    }

    @Override
    public int getCurrentLives() {
        return entity.getCurrentLives();
    }

    @Override
    public int getReservedLives() {
        return entity.getReservedLives();
    }

    @Override
    public int getTotalLivesLost() {
        return entity.getTotalLivesLost();
    }

    @Override
    public void requireActive() {
        if (!entity.isActive()) {
            throw new AccountInactiveException(accountId);
        }
    }

    @Override
    public BigDecimal moveBalance(BigDecimal delta) {
        return entity.moveBalance(delta);
    }

    @Override
    public boolean wouldUncoverReservedBalance(BigDecimal resultingBalance) {
        return entity.wouldUncoverReservedBalance(resultingBalance);
    }

    @Override
    public void reserveBalance(BigDecimal amount) {
        entity.reserveBalance(amount);
    }

    @Override
    public void releaseReservedBalance(BigDecimal amount) {
        entity.releaseReservedBalance(amount);
    }

    @Override
    public BigDecimal chargeReservedBalance(BigDecimal amount) {
        return entity.chargeReservedBalance(amount);
    }

    @Override
    public int creditLives(int requested, int maxLives) {
        return entity.creditLives(requested, maxLives);
    }

    @Override
    public void debitLives(int quantity) {
        entity.debitLives(quantity);
    }

    @Override
    public boolean wouldUncoverReservedLives(int quantity) {
        return entity.wouldUncoverReservedLives(quantity);
    }

    @Override
    public void reserveLife() {
        entity.reserveLife();
    }

    @Override
    public void releaseReservedLife() {
        entity.releaseReservedLife();
    }

    @Override
    public void chargeReservedLife() {
        entity.chargeReservedLife();
    }

    @Override
    public void countLifeLost() {
        entity.countLifeLost();
    }

    @Override
    public void restoreLifeLost() {
        entity.restoreLifeLost();
    }

    public void setTotalBalance(BigDecimal totalBalance) {
        entity.setTotalBalance(totalBalance);
    }

    public void setReservedBalance(BigDecimal reservedBalance) {
        entity.setReservedBalance(reservedBalance);
    }

    public void setCurrentLives(int currentLives) {
        entity.setCurrentLives(currentLives);
    }

    public void setReservedLives(int reservedLives) {
        entity.setReservedLives(reservedLives);
    }

    public void setTotalLivesLost(int totalLivesLost) {
        entity.setTotalLivesLost(totalLivesLost);
    }

    @Override
    public void deactivate(AccountDeletionReason reason, Instant deletedAt) {
        entity.deactivate(reason, deletedAt);
    }

    @Override
    public void reactivate(String enrollmentId) {
        entity.reactivate(enrollmentId);
    }
}
