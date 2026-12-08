package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure local state invariants, without implementing any collaborator's accounting rules. */
class StudentAccountEntityTest {

    @Test
    void deactivationRequiresRealReservationReleaseAndNeverZerosCounters() {
        StudentAccountEntity account = account();
        account.setReservedBalance(BigDecimal.ONE);
        assertThrows(IllegalStateException.class,
                () -> account.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.now()));
        assertEquals(new BigDecimal("1.00"), account.getReservedBalance());
        account.setReservedBalance(BigDecimal.ZERO);
        account.setReservedLives(1);
        assertThrows(IllegalStateException.class,
                () -> account.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.now()));
        assertEquals(1, account.getReservedLives());
        assertTrue(account.isActive());
    }

    @Test
    void archivalCannotBeDowngradedOrReactivated() {
        StudentAccountEntity account = account();
        Instant deletion = Instant.parse("2026-09-22T12:00:00Z");
        account.deactivate(AccountDeletionReason.COURSE_ARCHIVED, deletion);
        account.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, deletion.plusSeconds(1));
        assertEquals(AccountDeletionReason.COURSE_ARCHIVED, account.getDeletionReason());
        assertEquals(deletion, account.getDeletedDatetime());
        assertThrows(IllegalStateException.class, () -> account.reactivate("new-enrollment"));
    }

    @Test
    void reactivationClearsDeletionMetadataAndPreservesValues() {
        StudentAccountEntity account = account();
        account.setTotalBalance(new BigDecimal("-2.34"));
        account.setCurrentLives(9);
        account.setTotalLivesLost(4);
        Instant deletion = Instant.now();
        account.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, deletion);
        account.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, deletion.plusSeconds(1));
        assertEquals(deletion, account.getDeletedDatetime());
        account.reactivate("new-enrollment");
        assertNull(account.getDeletionReason());
        assertNull(account.getDeletedDatetime());
        assertEquals(new BigDecimal("-2.34"), account.getTotalBalance());
        assertEquals(9, account.getCurrentLives());
        assertEquals(4, account.getTotalLivesLost());
    }

    @Test
    void invalidAmountsAndNegativeCountersAreRejectedWithoutRounding() {
        StudentAccountEntity account = account();
        assertThrows(ArithmeticException.class, () -> account.setTotalBalance(new BigDecimal("1.001")));
        assertThrows(IllegalArgumentException.class, () -> account.setTotalBalance(new BigDecimal("10000000000.00")));
        assertThrows(IllegalArgumentException.class, () -> account.setReservedBalance(new BigDecimal("-0.01")));
        assertThrows(IllegalArgumentException.class, () -> account.setCurrentLives(-1));
        assertThrows(IllegalArgumentException.class, () -> account.setReservedLives(-1));
        assertThrows(IllegalArgumentException.class, () -> account.setTotalLivesLost(-1));
        assertThrows(NullPointerException.class, () -> account.setTotalBalance(null));
    }

    @Test
    void inactiveStateRejectsNewReservations() {
        StudentAccountEntity account = account();
        account.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.now());
        assertThrows(IllegalArgumentException.class, () -> account.setReservedBalance(BigDecimal.ONE));
        assertThrows(IllegalArgumentException.class, () -> account.setReservedLives(1));
        account.setReservedBalance(BigDecimal.ZERO);
        account.setReservedLives(0);
    }

    @Test
    void transientCreationRequiresValidExternalReferences() {
        AccountKey key = new AccountKey("student", "cohort");
        assertThrows(IllegalArgumentException.class, () -> StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, key, " ", "actor"));
        assertThrows(IllegalArgumentException.class, () -> StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, key, "enrollment", null));
        assertThrows(IllegalArgumentException.class, () -> StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID,
                key, "x".repeat(37), "actor"));
        assertThrows(IllegalArgumentException.class,
                () -> StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, new AccountKey("x".repeat(37), "cohort"), "enrollment", "actor"));
        assertEquals("actor", StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, key, "enrollment", "actor").getLastUpdatedUser());
        assertThrows(NullPointerException.class, () -> StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, null, "enrollment", "actor"));
    }

    private StudentAccountEntity account() {
        return StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, new AccountKey("student", "cohort"), "enrollment", "actor");
    }
}
