package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChallengeCreditAlreadyAppliedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidChallengeCreditAmountException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsCreditMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsDebitMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsCreditServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.LedgerWriteServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Credit service coordination: one balance update, exact exceptions, one event. */
@ExtendWith(MockitoExtension.class)
class CoinsCreditServiceTest {
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final CoinsLedgerRepository repository = mock(CoinsLedgerRepository.class);
    private final CoinsAccountPort accountPort = mock(CoinsAccountPort.class);
    private final OutboxEventPort outboxPort = mock(OutboxEventPort.class);

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private final CoinsCreditServiceImpl service = new CoinsCreditServiceImpl(accountPort,
            new LedgerWriteServiceImpl(repository, accountPort, outboxPort, new MappersConfig().objectMapper(),
                    new CoinsDebitMetrics(registry)), repository,
            new CoinsCreditMetrics(registry));

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private double count(String result) {
        return registry.get(CoinsCreditMetrics.CREDIT).tag("result", result).counter().count();
    }

    /** Ends the simulated transaction the way the transaction manager does. */
    private static void finish(boolean committed) {
        List<TransactionSynchronization> synchronizations =
                TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        for (TransactionSynchronization synchronization : synchronizations) {
            if (committed) {
                synchronization.afterCommit();
            }
            synchronization.afterCompletion(committed ? TransactionSynchronization.STATUS_COMMITTED
                    : TransactionSynchronization.STATUS_ROLLED_BACK);
        }
    }

    private CoinsAccountHandleStub activeAccount(BigDecimal balance) {
        return new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true, balance);
    }

    @Test
    void applyChallengeCreditUpdatesBalanceExactlyOnceAndRecordsCredit() {
        CoinsAccountHandleStub account = activeAccount(new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);
        when(accountPort.findById(ACCOUNT)).thenReturn(account);

        CoinsLedgerEntryEntity entry = service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1",
                new BigDecimal("25.50"));

        assertEquals(0, new BigDecimal("125.50").compareTo(account.getTotalBalance()));
        assertEquals(CoinMovementType.CHALLENGE_CREDIT, entry.getMovementType());
        assertEquals("challenge-1", entry.getSourceReferenceId());
        assertEquals(0, new BigDecimal("125.50").compareTo(entry.getBalanceAfter()));
        verify(accountPort).saveLocked(account);
        verify(accountPort).lockById(ACCOUNT);
        verify(repository).insert(entry);
        ArgumentCaptor<OutboxMessage> captured = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxPort).append(captured.capture());
        assertEquals("BALANCE_CREDITED", captured.getValue().getEventType());
    }

    @Test
    void zeroOrNegativeAwardIsRejectedBeforeTouchingAnything() {
        assertThrows(InvalidChallengeCreditAmountException.class,
                () -> service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1", BigDecimal.ZERO));
        assertThrows(InvalidChallengeCreditAmountException.class,
                () -> service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1", new BigDecimal("-5.00")));
        assertThrows(InvalidChallengeCreditAmountException.class,
                () -> service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1", null));
        verify(accountPort, never()).lockById(any());
        verify(repository, never()).insert(any());
        verify(outboxPort, never()).append(any());
        assertEquals(3, count("rejected"));
        assertEquals(0, count("credited"));
    }

    @Test
    void aCreditIsCountedOnlyAfterTheTransactionCommits() {
        CoinsAccountHandleStub account = activeAccount(new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);
        when(accountPort.findById(ACCOUNT)).thenReturn(account);
        TransactionSynchronizationManager.initSynchronization();

        service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1", new BigDecimal("25.50"));

        assertEquals(0, count("credited"), "nothing is counted while the transaction is open");
        finish(true);
        assertEquals(1, count("credited"));
        assertEquals(0, count("rejected"));
    }

    @Test
    void aRolledBackCreditIsNotCounted() {
        CoinsAccountHandleStub account = activeAccount(new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);
        when(accountPort.findById(ACCOUNT)).thenReturn(account);
        TransactionSynchronizationManager.initSynchronization();

        service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1", new BigDecimal("25.50"));
        finish(false);

        assertEquals(0, count("credited"));
    }

    @Test
    void aCreditWithoutTransactionIsCountedRightAway() {
        CoinsAccountHandleStub account = activeAccount(new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);
        when(accountPort.findById(ACCOUNT)).thenReturn(account);

        service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1", new BigDecimal("25.50"));

        assertEquals(1, count("credited"));
    }

    @Test
    void anInactiveOrMissingAccountIsNotCountedAsCreditRejection() {
        when(accountPort.lockById(ACCOUNT)).thenThrow(new AccountNotFoundException(ACCOUNT));
        assertThrows(AccountNotFoundException.class,
                () -> service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1", new BigDecimal("25.00")));

        assertEquals(0, count("rejected"));
        assertEquals(0, count("credited"));
    }

    @Test
    void missingAccountPropagatesTheCanonicalExceptionWithoutWrapping() {
        when(accountPort.lockById(ACCOUNT)).thenThrow(new AccountNotFoundException(ACCOUNT));
        assertThrows(AccountNotFoundException.class,
                () -> service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1", new BigDecimal("25.00")));
        verify(repository, never()).insert(any());
        verify(outboxPort, never()).append(any());
    }

    @Test
    void inactiveAccountPropagatesTheCanonicalExceptionWithoutAnyWrite() {
        CoinsAccountHandleStub inactive = new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", false,
                new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(inactive);
        assertThrows(AccountInactiveException.class,
                () -> service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1", new BigDecimal("25.00")));
        assertEquals(0, new BigDecimal("100.00").compareTo(inactive.getTotalBalance()));
        verify(accountPort, never()).saveLocked(any());
        verify(repository, never()).insert(any());
        verify(outboxPort, never()).append(any());
    }

    @Test
    void anAttemptThatAlreadyCreditedIsRejectedWithoutTouchingBalanceOrLedger() {
        CoinsAccountHandleStub account = activeAccount(new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);
        when(repository.existsChallengeCredit(ACCOUNT, "challenge-1")).thenReturn(true);

        ChallengeCreditAlreadyAppliedException error = assertThrows(ChallengeCreditAlreadyAppliedException.class,
                () -> service.applyChallengeCredit("evt-2", ACCOUNT, "challenge-1", new BigDecimal("25.00")));

        assertEquals(ACCOUNT, error.getAccountId());
        assertEquals("challenge-1", error.getChallengeId());
        assertEquals(0, new BigDecimal("100.00").compareTo(account.getTotalBalance()));
        verify(accountPort, never()).saveLocked(any());
        verify(repository, never()).insert(any());
        verify(outboxPort, never()).append(any());
        // Counted on its own, apart from the amount rejection and from a credit that was applied.
        assertEquals(1, count("already_settled"));
        assertEquals(0, count("rejected"));
        assertEquals(0, count("credited"));
    }

    @Test
    void theAlreadyCreditedCheckRunsAfterTheLockOfTheAccount() {
        CoinsAccountHandleStub account = activeAccount(new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);
        when(repository.existsChallengeCredit(ACCOUNT, "challenge-1")).thenReturn(true);

        assertThrows(ChallengeCreditAlreadyAppliedException.class,
                () -> service.applyChallengeCredit("evt-2", ACCOUNT, "challenge-1", new BigDecimal("25.00")));

        InOrder order = inOrder(accountPort, repository);
        order.verify(accountPort).lockById(ACCOUNT);
        order.verify(repository).existsChallengeCredit(ACCOUNT, "challenge-1");
    }

    @Test
    void aCreditOfAnotherAttemptDoesNotBlockThisOne() {
        CoinsAccountHandleStub account = activeAccount(new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);
        when(accountPort.findById(ACCOUNT)).thenReturn(account);
        when(repository.existsChallengeCredit(ACCOUNT, "challenge-1")).thenReturn(false);

        service.applyChallengeCredit("evt-3", ACCOUNT, "challenge-1", new BigDecimal("25.00"));

        assertEquals(0, new BigDecimal("125.00").compareTo(account.getTotalBalance()));
    }

    @Test
    void aFailureInsideTheCallerTransactionRollsTheCreditBack() {
        CoinsAccountHandleStub account = activeAccount(new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);
        when(accountPort.findById(ACCOUNT)).thenReturn(account);
        doThrow(new IllegalStateException("db down")).when(repository)
                .insert(any(CoinsLedgerEntryEntity.class));

        assertThrows(IllegalStateException.class,
                () -> service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1", new BigDecimal("25.00")));
    }

    @Test
    void aBonusSplitsTheCreditInTwoEntriesOfTheSameAttempt() {
        CoinsAccountHandleStub account = activeAccount(new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);
        when(accountPort.findById(ACCOUNT)).thenReturn(account);

        CoinsLedgerEntryEntity first = service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1",
                new BigDecimal("214.00"), new BigDecimal("114.00"));

        ArgumentCaptor<CoinsLedgerEntryEntity> entries = ArgumentCaptor.forClass(CoinsLedgerEntryEntity.class);
        verify(repository, org.mockito.Mockito.times(2)).insert(entries.capture());
        CoinsLedgerEntryEntity credit = entries.getAllValues().get(0);
        CoinsLedgerEntryEntity bonus = entries.getAllValues().get(1);
        assertEquals(CoinMovementType.CHALLENGE_CREDIT, credit.getMovementType());
        assertEquals(0, new BigDecimal("100.00").compareTo(credit.getAmount()));
        assertEquals(0, new BigDecimal("200.00").compareTo(credit.getBalanceAfter()));
        assertEquals(CoinMovementType.CHALLENGE_BONUS_CREDIT, bonus.getMovementType());
        assertEquals(0, new BigDecimal("114.00").compareTo(bonus.getAmount()));
        assertEquals(0, new BigDecimal("314.00").compareTo(bonus.getBalanceAfter()));
        assertEquals("challenge-1", credit.getSourceReferenceId());
        assertEquals("challenge-1", bonus.getSourceReferenceId());
        assertEquals(credit, first);
        assertEquals(0, new BigDecimal("314.00").compareTo(account.getTotalBalance()));
        verify(outboxPort, org.mockito.Mockito.times(2)).append(any());
        assertEquals(1, count("credited"));
    }

    @Test
    void bonusesThatAreTheWholeAmountWriteOnlyTheBonus() {
        CoinsAccountHandleStub account = activeAccount(new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);
        when(accountPort.findById(ACCOUNT)).thenReturn(account);

        CoinsLedgerEntryEntity entry = service.applyChallengeCredit("evt-1", ACCOUNT, "challenge-1",
                new BigDecimal("50.00"), new BigDecimal("50.00"));

        assertEquals(CoinMovementType.CHALLENGE_BONUS_CREDIT, entry.getMovementType());
        verify(repository).insert(entry);
        assertEquals(0, new BigDecimal("150.00").compareTo(account.getTotalBalance()));
    }

    @Test
    void aBonusAboveTheTotalOrNegativeIsRejectedBeforeTouchingAnything() {
        assertThrows(InvalidChallengeCreditAmountException.class, () -> service.applyChallengeCredit("evt-1",
                ACCOUNT, "challenge-1", new BigDecimal("50.00"), new BigDecimal("50.01")));
        assertThrows(InvalidChallengeCreditAmountException.class, () -> service.applyChallengeCredit("evt-1",
                ACCOUNT, "challenge-1", new BigDecimal("50.00"), new BigDecimal("-1.00")));
        verify(accountPort, never()).lockById(any());
        verify(repository, never()).insert(any());
    }
}
