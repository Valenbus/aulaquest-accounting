package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestRewardResponse;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChestAttemptConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChestRewardRejectedException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.impl.coins.ChestRewardServiceImpl;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * How a credit stopped by a constraint leaves the service (only the attempt index is a conflict), and
 * the limit of one reward and of the balance (#520, COIN-07).
 */
class ChestRewardServiceImplTest {

    private static final String STUDENT = "student-1";
    private static final String COURSE = "course-1";
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final UUID ATTEMPT = UUID.randomUUID();
    private static final BigDecimal TWO = new BigDecimal("2");
    private static final BigDecimal LIMIT = new BigDecimal("100");
    private static final BigDecimal MAX_BALANCE = new BigDecimal("9999999999.99");

    private final CoinsAccountPort accounts = mock(CoinsAccountPort.class);
    private final CoinsAccountHandle handle = mock(CoinsAccountHandle.class);
    private final LedgerWriteService ledger = mock(LedgerWriteService.class);
    private final CoinsLedgerRepository repository = mock(CoinsLedgerRepository.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final ChestRewardServiceImpl service =
            new ChestRewardServiceImpl(accounts, ledger, repository, new AuditLogger(), transactions, LIMIT);

    @BeforeEach
    void anUnusedAttempt() {
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(accounts.findAccountIdByKey(STUDENT, COURSE)).thenReturn(Optional.of(ACCOUNT));
        when(accounts.lockById(ACCOUNT)).thenReturn(handle);
        when(handle.getTotalBalance()).thenReturn(BigDecimal.ZERO);
        when(repository.findChestReward(anyString())).thenReturn(Optional.empty());
    }

    @Test
    void theAttemptIndexIsTheConflictOfAnAttemptAlreadyUsedAndLeavesItsAuditLine() {
        when(ledger.post(any(), any(LedgerEntryDraft.class))).thenThrow(constraint(
                "Duplicate entry 'x' for key 'coins_ledgers.uq_coins_ledgers_chest_reward'"));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(ChestAttemptConflictException.class, this::credit);

            List<String> lines = audit.lines("CHEST_REWARD_CREDITED");
            assertEquals(1, lines.size());
            Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
            assertEquals("REJECTED", fields.get("result"));
            assertEquals("ATTEMPT_ALREADY_USED", fields.get("reason"));
            assertEquals(ACCOUNT.toString(), fields.get("accountId"));
        }
    }

    @Test
    void anyOtherConstraintKeepsGoingAsItWas() {
        DataIntegrityViolationException other = constraint("Duplicate entry 'x' for key 'some_other_index'");
        when(ledger.post(any(), any(LedgerEntryDraft.class))).thenThrow(other);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertSame(other, assertThrows(DataIntegrityViolationException.class, this::credit));
            assertTrue(audit.lines("CHEST_REWARD_CREDITED").isEmpty());
        }
    }

    @Test
    void aRewardAboveTheLimitIsRefusedWithoutWritingAndLeavesItsAuditLine() {
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            ChestRewardRejectedException refused = assertThrows(ChestRewardRejectedException.class,
                    () -> credit(new BigDecimal("100.01")));

            assertEquals(ApiErrorCode.CHEST_REWARD_AMOUNT_TOO_LARGE, refused.getErrorCode());
            verify(ledger, never()).post(any(), any());
            verify(accounts, never()).saveLocked(any());
            Map<String, String> fields = AuditLogCapture.fields(audit.lines("CHEST_REWARD_CREDITED").get(0));
            assertEquals("REJECTED", fields.get("result"));
            assertEquals("CHEST_REWARD_AMOUNT_TOO_LARGE", fields.get("reason"));
        }
    }

    @Test
    void aRewardOfExactlyTheLimitIsCredited() {
        when(ledger.post(any(), any(LedgerEntryDraft.class))).thenReturn(entry(LIMIT));

        assertEquals(ChestRewardResponse.Status.APPLIED, credit(LIMIT).status());
    }

    @Test
    void aRewardThatWouldPassTheMaximumBalanceIsRefusedInsteadOfFailingInTheDatabase() {
        when(handle.getTotalBalance()).thenReturn(MAX_BALANCE.subtract(BigDecimal.ONE));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            ChestRewardRejectedException refused = assertThrows(ChestRewardRejectedException.class,
                    () -> credit(TWO));

            assertEquals(ApiErrorCode.CHEST_REWARD_BALANCE_OVERFLOW, refused.getErrorCode());
            verify(ledger, never()).post(any(), any());
            assertEquals("CHEST_REWARD_BALANCE_OVERFLOW",
                    AuditLogCapture.fields(audit.lines("CHEST_REWARD_CREDITED").get(0)).get("reason"));
        }
    }

    @Test
    void aRewardThatLeavesTheBalanceExactlyAtTheMaximumIsCredited() {
        when(handle.getTotalBalance()).thenReturn(MAX_BALANCE.subtract(TWO));
        when(ledger.post(any(), any(LedgerEntryDraft.class))).thenReturn(entry(TWO));

        assertEquals(ChestRewardResponse.Status.APPLIED, credit(TWO).status());
    }

    @Test
    void aRetryOfARewardAlreadyCreditedAboveTheLimitStillAnswersAlreadyApplied() {
        BigDecimal earlier = new BigDecimal("500");
        when(repository.findChestReward(ATTEMPT.toString())).thenReturn(Optional.of(entry(earlier)));

        assertEquals(ChestRewardResponse.Status.ALREADY_APPLIED, credit(earlier).status());
        verify(ledger, never()).post(any(), any());
    }

    @Test
    void aLimitThatIsNotPositiveStopsTheStartup() {
        for (BigDecimal limit : new BigDecimal[] {BigDecimal.ZERO, new BigDecimal("-1"), null}) {
            assertThrows(IllegalArgumentException.class, () -> new ChestRewardServiceImpl(accounts, ledger,
                    repository, new AuditLogger(), transactions, limit));
        }
    }

    private ChestRewardResponse credit() {
        return credit(TWO);
    }

    private ChestRewardResponse credit(BigDecimal amount) {
        return service.credit(STUDENT, COURSE, ATTEMPT, amount, "roadmap-service");
    }

    private static CoinsLedgerEntryEntity entry(BigDecimal amount) {
        return CoinsLedgerEntryEntity.record(UUID.randomUUID(), ACCOUNT, amount, amount,
                CoinMovementType.CHEST_REWARD_CREDIT, ATTEMPT.toString(), null, null, null, null, "system");
    }

    private static DataIntegrityViolationException constraint(String message) {
        return new DataIntegrityViolationException("could not execute statement", new RuntimeException(message));
    }
}
