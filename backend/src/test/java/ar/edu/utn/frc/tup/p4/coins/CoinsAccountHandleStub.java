package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;

import java.math.BigDecimal;
import java.util.UUID;

/** In-memory account handle for coins tests; mirrors person 1's managed handle. */
public final class CoinsAccountHandleStub implements CoinsAccountHandle {

    private final UUID accountId;
    private final String studentId;
    private final String courseCohortId;
    private final boolean active;
    private final BigDecimal reservedBalance;
    private BigDecimal totalBalance;

    /**
     * Creates a handle with the given identity and balance and nothing reserved.
     * @param owner account identifier
     * @param student external student identifier
     * @param cohort external cohort identifier
     * @param enabled activity state
     * @param balance initial total balance
     */
    public CoinsAccountHandleStub(UUID owner, String student, String cohort, boolean enabled, BigDecimal balance) {
        this(owner, student, cohort, enabled, balance, BigDecimal.ZERO);
    }

    /**
     * Creates a handle with the given identity, balance and reserved balance.
     * @param owner account identifier
     * @param student external student identifier
     * @param cohort external cohort identifier
     * @param enabled activity state
     * @param balance initial total balance
     * @param reserved balance held by PENDING coin holds
     */
    public CoinsAccountHandleStub(UUID owner, String student, String cohort, boolean enabled, BigDecimal balance,
                                  BigDecimal reserved) {
        this.accountId = owner;
        this.studentId = student;
        this.courseCohortId = cohort;
        this.active = enabled;
        this.totalBalance = balance;
        this.reservedBalance = reserved;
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
    public BigDecimal getTotalBalance() {
        return totalBalance;
    }

    @Override
    public BigDecimal getReservedBalance() {
        return reservedBalance;
    }

    @Override
    public BigDecimal moveBalance(BigDecimal delta) {
        BigDecimal resulting = totalBalance.add(delta);
        // The account's rule (#517): only a debit must leave the reserved coins covered.
        if (delta.signum() < 0 && reservedBalance.signum() > 0 && reservedBalance.compareTo(resulting) > 0) {
            throw new IllegalStateException("reservedBalance exceeds totalBalance");
        }
        totalBalance = resulting;
        return resulting;
    }

    @Override
    public boolean wouldUncoverReservedBalance(BigDecimal resultingBalance) {
        return reservedBalance.signum() > 0 && resultingBalance.compareTo(reservedBalance) < 0;
    }

    public void setTotalBalance(BigDecimal balance) {
        this.totalBalance = balance;
    }

    @Override
    public void requireActive() {
        if (!active) {
            throw new AccountInactiveException(accountId);
        }
    }
}
