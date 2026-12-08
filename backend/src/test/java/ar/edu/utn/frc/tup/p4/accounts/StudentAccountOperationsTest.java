package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.slf4j.event.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The account's own coin and life operations (#517): each keeps its counters valid by itself. */
class StudentAccountOperationsTest {

    @Test
    void aBalanceMoveMayGoNegativeWithoutReservations() {
        StudentAccountEntity account = account("5.00", "0");

        assertEquals(new BigDecimal("7.50"), account.moveBalance(new BigDecimal("2.50")));
        assertEquals(new BigDecimal("-0.50"), account.moveBalance(new BigDecimal("-8")));
        assertEquals(new BigDecimal("-0.50"), account.getTotalBalance());
    }

    @Test
    void aBalanceMoveNeverLeavesReservedCoinsUncovered() {
        StudentAccountEntity account = account("10", "4");

        assertEquals(new BigDecimal("4.00"), account.moveBalance(new BigDecimal("-6")));
        assertCritical(() -> account.moveBalance(new BigDecimal("-0.01")));
        assertEquals(new BigDecimal("4.00"), account.getTotalBalance());
    }

    @Test
    void aCreditAlwaysPassesAlsoOnAnAccountAlreadyBelowItsReservations() {
        StudentAccountEntity account = account("100", "100");
        account.setTotalBalance(new BigDecimal("50"));

        try (LogCapture log = LogCapture.start(StudentAccountEntity.class, Level.ERROR)) {
            assertEquals(new BigDecimal("60.00"), account.moveBalance(BigDecimal.TEN));
            assertEquals(List.of(), log.messages());
        }
        assertCritical(() -> account.moveBalance(new BigDecimal("-0.01")));
        assertEquals(new BigDecimal("60.00"), account.getTotalBalance());
    }

    @Test
    void theBlockingRuleOnlyAppliesWhileCoinsAreReserved() {
        StudentAccountEntity reserved = account("10", "4");
        StudentAccountEntity free = account("10", "0");

        assertTrue(reserved.wouldUncoverReservedBalance(new BigDecimal("3.99")));
        assertFalse(reserved.wouldUncoverReservedBalance(new BigDecimal("4")));
        assertFalse(free.wouldUncoverReservedBalance(new BigDecimal("-50")));
    }

    @Test
    void aHoldReservesReleasesAndChargesItsCoins() {
        StudentAccountEntity account = account("10", "0");

        account.reserveBalance(new BigDecimal("6"));
        account.reserveBalance(new BigDecimal("1.50"));
        account.releaseReservedBalance(new BigDecimal("1.50"));
        assertEquals(new BigDecimal("4.00"), account.chargeReservedBalance(new BigDecimal("6")));

        assertEquals(new BigDecimal("4.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("0.00"), account.getReservedBalance());
    }

    @Test
    void reservedCoinsNeverExceedTheTotalNorGoBelowZero() {
        StudentAccountEntity account = account("5", "4");

        assertCritical(() -> account.reserveBalance(new BigDecimal("1.01")));
        assertCritical(() -> account.releaseReservedBalance(new BigDecimal("4.01")));
        assertCritical(() -> account.chargeReservedBalance(new BigDecimal("4.01")));
        assertEquals(new BigDecimal("5.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("4.00"), account.getReservedBalance());
    }

    @Test
    void aReservationOfNoCoinsOrOnAnInactiveAccountIsRejected() {
        StudentAccountEntity account = account("5", "0");

        assertThrows(IllegalArgumentException.class, () -> account.reserveBalance(BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class, () -> account.releaseReservedBalance(new BigDecimal("-1")));
        assertThrows(ArithmeticException.class, () -> account.moveBalance(new BigDecimal("0.001")));
        account.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.now());
        assertThrows(IllegalStateException.class, () -> account.reserveBalance(BigDecimal.ONE));
        assertThrows(IllegalStateException.class, account::reserveLife);
    }

    @Test
    void aLifeCreditIsTruncatedAtTheMaximumAndReturnsWhatItApplied() {
        StudentAccountEntity account = lives(1, 0);

        assertEquals(1, account.creditLives(1, 3));
        assertEquals(1, account.creditLives(5, 3));
        assertEquals(0, account.creditLives(1, 3));
        assertEquals(3, account.getCurrentLives());
        // A lowered maximum keeps the stocked lives and credits none.
        assertEquals(0, account.creditLives(2, 1));
        assertEquals(0, account.creditLives(1, 0));
        assertEquals(3, account.getCurrentLives());
        assertThrows(IllegalArgumentException.class, () -> account.creditLives(-1, 3));
    }

    @Test
    void aLifeDebitNeverTakesReservedLives() {
        StudentAccountEntity account = lives(3, 0);
        account.reserveLife();

        assertFalse(account.wouldUncoverReservedLives(2));
        assertTrue(account.wouldUncoverReservedLives(3));
        account.debitLives(2);
        assertCritical(() -> account.debitLives(1));
        assertEquals(1, account.getCurrentLives());
        assertEquals(1, account.getReservedLives());
        assertThrows(IllegalArgumentException.class, () -> account.debitLives(-1));
    }

    @Test
    void aLifeHoldReservesReleasesAndCharges() {
        StudentAccountEntity account = lives(2, 0);

        account.reserveLife();
        account.reserveLife();
        assertCritical(account::reserveLife);
        account.releaseReservedLife();
        account.chargeReservedLife();

        assertEquals(1, account.getCurrentLives());
        assertEquals(0, account.getReservedLives());
        assertEquals(1, account.getTotalLivesLost());
        assertCritical(account::releaseReservedLife);
        assertCritical(account::chargeReservedLife);
    }

    @Test
    void aChargedLifeMustLeaveTheOtherReservationsCovered() {
        StudentAccountEntity account = lives(2, 2);
        account.setCurrentLives(1);

        assertCritical(account::chargeReservedLife);
        assertEquals(2, account.getReservedLives());
        assertEquals(0, account.getTotalLivesLost());
    }

    @Test
    void aLossIsCountedAndGivenBackButNeverBelowZero() {
        StudentAccountEntity account = lives(3, 0);

        account.countLifeLost();
        account.restoreLifeLost();
        assertEquals(0, account.getTotalLivesLost());
        assertCritical(account::restoreLifeLost);
    }

    private static void assertCritical(Executable operation) {
        try (LogCapture log = LogCapture.start(StudentAccountEntity.class, Level.ERROR)) {
            assertThrows(IllegalStateException.class, operation);
            assertEquals(1, log.messages().size());
            assertTrue(log.messages().get(0).startsWith("CRITICAL: "), log.messages().get(0));
        }
    }

    private static StudentAccountEntity account(String total, String reserved) {
        StudentAccountEntity account = create();
        account.setTotalBalance(new BigDecimal(total));
        account.setReservedBalance(new BigDecimal(reserved));
        return account;
    }

    private static StudentAccountEntity lives(int current, int reserved) {
        StudentAccountEntity account = create();
        account.setCurrentLives(current);
        account.setReservedLives(reserved);
        return account;
    }

    private static StudentAccountEntity create() {
        return StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID,
                new AccountKey("student", "cohort"), "enrollment", "actor");
    }
}
