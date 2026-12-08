package ar.edu.utn.frc.tup.p4.services.impl.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Package-private {@link ReservedLives}, tested from the same package: a hold that
 * does not reserve exactly one life is logged as critical and stops. The arithmetic
 * of reservedLives is the account's own (StudentAccountOperationsTest).
 */
class ReservedLivesTest {

    private static final UUID ACCOUNT_ID = UUID.randomUUID();

    @Test
    void aHoldOfOneLifePasses() {
        assertDoesNotThrow(() -> ReservedLives.requireSingleLife(account(), pendingHold()));
    }

    @Test
    void aHoldThatDoesNotReserveExactlyOneLifeIsRejected() throws Exception {
        LifeHoldEntity hold = pendingHold();
        forceQuantity(hold, 2);

        assertThrows(IllegalStateException.class, () -> ReservedLives.requireSingleLife(account(), hold));
    }

    private static StudentAccount account() {
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(ACCOUNT_ID);
        return account;
    }

    private static LifeHoldEntity pendingHold() {
        return LifeHoldEntity.open(UUID.randomUUID(), ACCOUNT_ID, "student-1", "course-1", "chl-1", "11111111-1111-1111-1111-111111111111");
    }

    /** Simulates a corrupted row: production never lets quantity drift from SINGLE_LIFE. */
    private static void forceQuantity(LifeHoldEntity hold, int quantity) throws Exception {
        Field field = LifeHoldEntity.class.getDeclaredField("quantity");
        field.setAccessible(true);
        field.setInt(hold, quantity);
    }
}
