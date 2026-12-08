package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import lombok.RequiredArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Adapter that prevents mutation through read handles or handles whose transaction has ended. */
@RequiredArgsConstructor
final class JpaAccountHandle implements StudentAccount {
    /** Managed persistence state, never exposed to another module. */
    private final StudentAccountEntity entity;
    /** Persistence boundary that verifies the current transaction's lock. */
    private final StudentAccountRepository repository;
    /** True only for handles returned by the locking operations. */
    private final boolean writable;

    @Override
    public UUID getAccountId() {
        return entity.getId();
    }

    @Override
    public String getOrganizationId() {
        return entity.getOrganizationId();
    }

    @Override
    public AccountKey getKey() {
        return new AccountKey(entity.getStudentId(), entity.getCourseCohortId());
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
            throw new AccountInactiveException(entity.getId());
        }
    }

    @Override
    public BigDecimal moveBalance(BigDecimal delta) {
        return writableEntity(repository).moveBalance(delta);
    }

    @Override
    public boolean wouldUncoverReservedBalance(BigDecimal resultingBalance) {
        return entity.wouldUncoverReservedBalance(resultingBalance);
    }

    @Override
    public void reserveBalance(BigDecimal amount) {
        writableEntity(repository).reserveBalance(amount);
    }

    @Override
    public void releaseReservedBalance(BigDecimal amount) {
        writableEntity(repository).releaseReservedBalance(amount);
    }

    @Override
    public BigDecimal chargeReservedBalance(BigDecimal amount) {
        return writableEntity(repository).chargeReservedBalance(amount);
    }

    @Override
    public int creditLives(int requested, int maxLives) {
        return writableEntity(repository).creditLives(requested, maxLives);
    }

    @Override
    public void debitLives(int quantity) {
        writableEntity(repository).debitLives(quantity);
    }

    @Override
    public boolean wouldUncoverReservedLives(int quantity) {
        return entity.wouldUncoverReservedLives(quantity);
    }

    @Override
    public void reserveLife() {
        writableEntity(repository).reserveLife();
    }

    @Override
    public void releaseReservedLife() {
        writableEntity(repository).releaseReservedLife();
    }

    @Override
    public void chargeReservedLife() {
        writableEntity(repository).chargeReservedLife();
    }

    @Override
    public void countLifeLost() {
        writableEntity(repository).countLifeLost();
    }

    @Override
    public void restoreLifeLost() {
        writableEntity(repository).restoreLifeLost();
    }






    @Override
    public void deactivate(AccountDeletionReason reason, Instant deletedAt) {
        writableEntity(repository).deactivate(reason, deletedAt);
    }

    @Override
    public void reactivate(String enrollmentId) {
        writableEntity(repository).reactivate(enrollmentId);
    }

    // Same check, with this handle's own repository: the test fixtures set an
    // initial state on the locked entity through it (#517, AccountState).
    StudentAccountEntity writableEntity() {
        return writableEntity(repository);
    }

    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    StudentAccountEntity writableEntity(StudentAccountRepository expectedRepository) {
        if (!writable || repository != expectedRepository || !repository.hasWriteLock(entity)) {
            throw new IllegalStateException("Account handle is not writable in this transaction");
        }
        return entity;
    }
}
