package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import java.math.BigDecimal;
import java.util.UUID;

/** Minimal account handle double for unit and integration tests. */
public final class InventoryAccountHandleStub implements InventoryAccountHandle {

    private final UUID accountId;
    private final String studentId;
    private final String courseCohortId;
    private final boolean active;
    private final int currentLives;
    private final int reservedLives;
    private final BigDecimal totalBalance;
    private final BigDecimal reservedBalance;

    public InventoryAccountHandleStub(UUID accountId, String studentId, String courseCohortId, boolean active) {
        this(accountId, studentId, courseCohortId, active, 0, 0);
    }

    public InventoryAccountHandleStub(UUID accountId, String studentId, String courseCohortId, boolean active,
                                      int currentLives, int reservedLives) {
        this(accountId, studentId, courseCohortId, active, currentLives, reservedLives, BigDecimal.ZERO,
                BigDecimal.ZERO);
    }

    public InventoryAccountHandleStub(UUID accountId, String studentId, String courseCohortId, boolean active,
                                      int currentLives, int reservedLives, BigDecimal totalBalance,
                                      BigDecimal reservedBalance) {
        this.accountId = accountId;
        this.studentId = studentId;
        this.courseCohortId = courseCohortId;
        this.active = active;
        this.currentLives = currentLives;
        this.reservedLives = reservedLives;
        this.totalBalance = totalBalance;
        this.reservedBalance = reservedBalance;
    }

    @Override
    public UUID getAccountId() {
        return accountId;
    }

    @Override
    public String getStudentId() {
        return studentId;
    }

    @Override
    public String getCourseCohortId() {
        return courseCohortId;
    }

    @Override
    public boolean isActive() {
        return active;
    }

    @Override
    public int getCurrentLives() {
        return currentLives;
    }

    @Override
    public int getReservedLives() {
        return reservedLives;
    }

    @Override
    public BigDecimal getTotalBalance() {
        return totalBalance;
    }

    @Override
    public BigDecimal getReservedBalance() {
        return reservedBalance;
    }

    @Override
    public void requireActive() {
        if (!active) {
            throw new AccountInactiveException(accountId);
        }
    }
}
