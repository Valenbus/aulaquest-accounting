package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.AdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidLedgerAmountException;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.impl.coins.ChallengeAdjustmentServiceImpl;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Coordination tests of the adjustment of a rectified attempt; real persistence lives in MySQL. */
class ChallengeAdjustmentServiceTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String ATTEMPT = "att-1";

    private final CoinsAccountPort accountPort = mock(CoinsAccountPort.class);
    private final LedgerWriteService writeService = mock(LedgerWriteService.class);
    private final ChallengeAdjustmentServiceImpl service =
            new ChallengeAdjustmentServiceImpl(accountPort, writeService);

    private CoinsAccountHandleStub anAccountWith(String total, String reserved) {
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                new BigDecimal(total), new BigDecimal(reserved));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);
        LedgerPostingStub.postsLikeTheWriter(writeService);
        return account;
    }

    private LedgerEntryDraft theDraft() {
        ArgumentCaptor<LedgerEntryDraft> captor = ArgumentCaptor.forClass(LedgerEntryDraft.class);
        verify(writeService).post(any(), captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("Un delta positivo escribe un CHALLENGE_ADJUSTMENT_CREDIT y sube el saldo")
    void aPositiveDeltaWritesAnAdjustmentCredit() {
        CoinsAccountHandleStub account = anAccountWith("100.00", "0");

        service.applyAdjustment(ACCOUNT, ATTEMPT, new BigDecimal("20.00"), 4);

        LedgerEntryDraft draft = theDraft();
        assertEquals(CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT, draft.movementType());
        assertEquals(4, draft.resultRevision(), "the revision of the rectification goes with the entry");
        assertEquals(new BigDecimal("20.00"), draft.amount());
        assertEquals(new BigDecimal("120.00"), draft.balanceAfter());
        assertEquals(ATTEMPT, draft.sourceReferenceId());
        assertNull(draft.reversionOfId());
        assertNull(draft.performedByActorId());
        assertEquals(new BigDecimal("120.00"), account.getTotalBalance());
        verify(writeService).post(eq(account), any());
    }

    @Test
    @DisplayName("Un delta negativo escribe un CHALLENGE_ADJUSTMENT_DEBIT y baja el saldo")
    void aNegativeDeltaWritesAnAdjustmentDebit() {
        CoinsAccountHandleStub account = anAccountWith("100.00", "0");

        service.applyAdjustment(ACCOUNT, ATTEMPT, new BigDecimal("-30.00"), 1);

        LedgerEntryDraft draft = theDraft();
        assertEquals(CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT, draft.movementType());
        assertEquals(new BigDecimal("-30.00"), draft.amount());
        assertEquals(new BigDecimal("70.00"), account.getTotalBalance());
    }

    @Test
    @DisplayName("Sin monedas reservadas un débito puede dejar el saldo negativo")
    void aDebitMayLeaveTheBalanceNegativeWithoutReservations() {
        CoinsAccountHandleStub account = anAccountWith("10.00", "0");

        service.applyAdjustment(ACCOUNT, ATTEMPT, new BigDecimal("-30.00"), 1);

        assertEquals(new BigDecimal("-20.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("-20.00"), theDraft().balanceAfter());
    }

    @Test
    @DisplayName("Un débito que dejaría el saldo por debajo de lo reservado se bloquea y no escribe nada")
    void aDebitBelowTheReservedBalanceIsBlocked() {
        CoinsAccountHandleStub account = anAccountWith("50.00", "40.00");

        assertThrows(AdjustmentBlockedByPendingHoldsException.class,
                () -> service.applyAdjustment(ACCOUNT, ATTEMPT, new BigDecimal("-20.00"), 1));

        verify(writeService, never()).post(any(), any());
        verify(accountPort, never()).saveLocked(any());
        assertEquals(new BigDecimal("50.00"), account.getTotalBalance());
    }

    @Test
    @DisplayName("Un débito que deja el saldo justo en lo reservado se permite")
    void aDebitThatLeavesExactlyTheReservedBalanceIsAllowed() {
        CoinsAccountHandleStub account = anAccountWith("50.00", "30.00");

        service.applyAdjustment(ACCOUNT, ATTEMPT, new BigDecimal("-20.00"), 1);

        assertEquals(new BigDecimal("30.00"), account.getTotalBalance());
    }

    @Test
    @DisplayName("Un crédito nunca se bloquea por las reservas")
    void aCreditIsNeverBlockedByReservations() {
        CoinsAccountHandleStub account = anAccountWith("10.00", "10.00");

        service.applyAdjustment(ACCOUNT, ATTEMPT, new BigDecimal("5.00"), 1);

        assertEquals(new BigDecimal("15.00"), account.getTotalBalance());
    }

    @Test
    @DisplayName("Un crédito pasa aunque la cuenta ya tenga más reservado que saldo")
    void aCreditPassesOnAnAccountAlreadyBelowItsReservations() {
        CoinsAccountHandleStub account = anAccountWith("50.00", "100.00");

        service.applyAdjustment(ACCOUNT, ATTEMPT, new BigDecimal("10.00"), 1);

        assertEquals(new BigDecimal("60.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("60.00"), theDraft().balanceAfter());
    }

    @Test
    @DisplayName("Un delta de 0 o ausente no es un asiento")
    void aZeroOrMissingDeltaIsNotAnEntry() {
        assertThrows(InvalidLedgerAmountException.class,
                () -> service.applyAdjustment(ACCOUNT, ATTEMPT, BigDecimal.ZERO, 1));
        assertThrows(InvalidLedgerAmountException.class, () -> service.applyAdjustment(ACCOUNT, ATTEMPT, null, 1));
        verify(writeService, never()).post(any(), any());
    }

    @Test
    @DisplayName("Una cuenta inactiva no se ajusta")
    void anInactiveAccountIsNotAdjusted() {
        when(accountPort.lockById(ACCOUNT)).thenReturn(
                new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", false, BigDecimal.TEN));

        assertThrows(AccountInactiveException.class,
                () -> service.applyAdjustment(ACCOUNT, ATTEMPT, new BigDecimal("5.00"), 1));
        verify(writeService, never()).post(any(), any());
    }
}
