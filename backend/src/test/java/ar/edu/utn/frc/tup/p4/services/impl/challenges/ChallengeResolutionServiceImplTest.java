package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.exceptions.challenges.ReversalDataMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.NothingToReverseException;
import java.util.Map;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAbortCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeInvalidPayloadCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalRejectionCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyAbortedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadySettledException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChallengeCreditAlreadyAppliedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidChallengeCreditAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryLateClosureService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeResolution;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.lives.LifeCreditService;
import ar.edu.utn.frc.tup.p4.services.lives.RecoveryCreditResult;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Tests de la sección C del plan de pruebas (idempotencia), primer incremento de TDD.
 */
class ChallengeResolutionServiceImplTest {
private final ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService lifeOutcomeService = org.mockito.Mockito.mock(
            ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService.class,
            inv -> inv.getMethod().getReturnType() == ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot.class
                    ? ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot.notSettled() : null);


    private static final String EVENT_ID = "evt-1";
    private static final String PRODUCER = "challenge-engine-test";
    private static final String SYSTEM_USER = "00000000-0000-0000-0000-000000000000";

    private final ProcessedEventRepository idempotencyPort = mock(ProcessedEventRepository.class);
    private final AccountAccessService accountAccessService = mock(AccountAccessService.class);
    private final ChallengeSettlementService settlementService = mock(ChallengeSettlementService.class);
    private final CoinsCreditService coinsCreditService = mock(CoinsCreditService.class);
    private final LifeHoldTransactionService lifeHoldTransactionService = mock(LifeHoldTransactionService.class);
    private final InventoryItemService inventoryItemService = mock(InventoryItemService.class);
    private final LifeCreditService lifeCreditService = mock(LifeCreditService.class);
    private final OutboxEventPort outboxEventPort = mock(OutboxEventPort.class);
    private final ChallengeAttemptReverser reverser = mock(ChallengeAttemptReverser.class);
    private final ChallengeResultRectifier rectifier = mock(ChallengeResultRectifier.class);

    private final AuditLogger auditLogger = new AuditLogger();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private ChallengeResolutionServiceImpl service;

    private final ObjectMapper objectMapper = new MappersConfig().objectMapper();

    /**
     * Mock, no una base real: {@link org.springframework.transaction.support.TransactionTemplate}
     * necesita un {@link PlatformTransactionManager} para demarcar la transacción, pero como
     * estos tests no tienen ningún motor de base atrás, alcanza con que "abrir transacción"
     * devuelva un status cualquiera y "comitear/revertir" no hagan nada.
     * <p><b>PENDIENTE:</b> no hay todavía un test de integración con MySQL real que
     * verifique el rollback "todo o nada" de la liquidación. Se deja para cuando el
     * flujo esté completo (life holds + vidas + ítems, con sus escritores reales).
     */
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(lifeHoldTransactionService.resolveLifeHold(any(), any(), any(), any())).thenReturn(mock(LifeHoldEntity.class));
        when(lifeCreditService.applyRecoveryCredit(any(), any(), any())).thenReturn(
                RecoveryCreditResult.applied(mock(LivesLedgerEntryEntity.class), 0, 3));
        ChallengeFlagAuditor flags = new ChallengeFlagAuditor(auditLogger);
        ChallengeClosureTransactions transactions = new ChallengeClosureTransactions(idempotencyPort,
                accountAccessService, transactionManager);
        ChallengeLiquidationReporter reporter = new ChallengeLiquidationReporter(outboxEventPort, objectMapper,
                auditLogger, new ChallengeLiquidationMetrics(meters));
        service = new ChallengeResolutionServiceImpl(
                new ChallengeLiquidationFlow(transactions, settlementService,
                        new ChallengeAttemptSettler(coinsCreditService, lifeHoldTransactionService,
                                inventoryItemService, lifeCreditService, flags, auditLogger,
                                mock(InventoryLateClosureService.class)),
                        reporter, lifeOutcomeService),
                new ChallengeAbortFlow(transactions, settlementService, lifeHoldTransactionService,
                        inventoryItemService, reporter, lifeOutcomeService),
                new ChallengeReversalFlow(transactions, reverser, reporter),
                new ChallengeRectificationFlow(transactions, rectifier, reporter));
    }

    @Test
    void redeliveryOfSameEventIdDoesNotInvokeAnyCollaborator() {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(0);

        service.resolveAttempt(command(EVENT_ID, PRODUCER, "stu-1", "crs-1", "chl-1",
                ChallengeType.NORMAL, AttemptStatus.APPROVED, new BigDecimal("100.00"), false, List.of()));

        verify(idempotencyPort).registerIfAbsent(EVENT_ID, "CHALLENGE_COMPLETED", PRODUCER);
        verifyNoInteractions(accountAccessService, coinsCreditService, lifeHoldTransactionService,
                inventoryItemService, lifeCreditService, outboxEventPort);
    }

    @Test
    void approvedAttemptWithoutShieldCallsCollaboratorsInOrderAsChallengeApproved() {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        BigDecimal coinsAwarded = new BigDecimal("100.00");
        UUID itemId = UUID.randomUUID();
        List<UUID> consumedItemIds = List.of(itemId);
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        holdExists(accountId, challengeId);
        when(inventoryItemService.anyIsShield(accountId, challengeId, consumedItemIds)).thenReturn(false);

        service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId, challengeId,
                ChallengeType.NORMAL, AttemptStatus.APPROVED, coinsAwarded, false, consumedItemIds));

        InOrder order = inOrder(coinsCreditService, lifeHoldTransactionService, inventoryItemService);
        order.verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, challengeId, coinsAwarded);
        order.verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, challengeId,
                LifeResolution.CHALLENGE_APPROVED);
        order.verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, challengeId,
                consumedItemIds, EVENT_ID, PRODUCER);
        verifyNoInteractions(lifeCreditService);
        assertApplied(EVENT_ID, "chl-1");
    }

    @Test
    void approvedAttemptWithSubstractLifeAuditsTheFlagAndStillCreditsAsChallengeApproved() {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        BigDecimal coinsAwarded = new BigDecimal("100.00");
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        holdExists(accountId, challengeId);
        when(inventoryItemService.anyIsShield(accountId, challengeId, List.of())).thenReturn(false);

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(
                command(EVENT_ID, PRODUCER, studentId, courseId, challengeId,
                        ChallengeType.NORMAL, AttemptStatus.APPROVED, coinsAwarded, true, List.of())));

        assertFlagMismatch(logs, "SUBTRACT_LIVE_TRUE_IN_APPROVED", accountId);
        verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, challengeId, coinsAwarded);
        verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, challengeId,
                LifeResolution.CHALLENGE_APPROVED);
        assertApplied(EVENT_ID, "chl-1");
    }

    /** Captures the CHALLENGE_FLAG_MISMATCH audit lines written while {@code action} runs. */
    private List<String> captureFlagAudit(Runnable action) {
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            action.run();
            return audit.lines("CHALLENGE_FLAG_MISMATCH");
        }
    }

    @Test
    void disapprovedAttemptResolvesLifeHoldAsChallengeFailedAndNeverCreditsCoins() {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        UUID accountId = UUID.randomUUID();
        List<UUID> consumedItemIds = List.of(UUID.randomUUID());

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        holdExists(accountId, challengeId);

        service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId, challengeId,
                ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, BigDecimal.ZERO, true, consumedItemIds));

        InOrder order = inOrder(lifeHoldTransactionService, inventoryItemService);
        order.verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, challengeId,
                LifeResolution.CHALLENGE_FAILED);
        order.verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, challengeId,
                consumedItemIds, EVENT_ID, PRODUCER);
        verify(inventoryItemService).anyIsShield(accountId, challengeId, consumedItemIds);
        verifyNoInteractions(coinsCreditService, lifeCreditService);
        assertApplied(EVENT_ID, "chl-1");
    }

    // ---- shield on a disapproved attempt: detected by the item, the flag is only checked -----

    @Test
    void disapprovedAttemptWithShieldAppliesTheShieldAndKeepsTheLife() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID shieldId = UUID.randomUUID();
        holdExists(accountId, "chl-1");
        when(inventoryItemService.anyIsShield(accountId, "chl-1", List.of(shieldId))).thenReturn(true);

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(
                attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, false, false, List.of(shieldId))));

        InOrder order = inOrder(lifeHoldTransactionService, inventoryItemService);
        order.verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, "chl-1",
                LifeResolution.SHIELD_APPLIED);
        order.verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1",
                List.of(shieldId), EVENT_ID, PRODUCER);
        assertThat(logs).isEmpty();
        verifyNoInteractions(coinsCreditService, lifeCreditService);
        assertApplied(EVENT_ID, "chl-1");
    }

    @Test
    void disapprovedAttemptWithShieldAndSubtractLiveTrueAuditsAndStillAppliesTheShield() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID shieldId = UUID.randomUUID();
        holdExists(accountId, "chl-1");
        when(inventoryItemService.anyIsShield(accountId, "chl-1", List.of(shieldId))).thenReturn(true);

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(
                attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, true, false, List.of(shieldId))));

        assertFlagMismatch(logs, "SUBTRACT_LIVE_TRUE_WITH_SHIELD", accountId);
        verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, "chl-1",
                LifeResolution.SHIELD_APPLIED);
    }

    @Test
    void disapprovedAttemptWithoutShieldAndSubtractLiveFalseAuditsAndStillLosesTheLife() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        holdExists(accountId, "chl-1");

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(
                attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, false, false, List.of())));

        assertFlagMismatch(logs, "SUBTRACT_LIVE_NOT_TRUE_WITHOUT_SHIELD", accountId);
        verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, "chl-1",
                LifeResolution.CHALLENGE_FAILED);
    }

    // ---- without life at stake a shield is never spent ----------------------------------------

    @Test
    void disapprovedAttemptWithoutHoldDoesNotSpendTheShieldAndAuditsIt() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID shieldId = UUID.randomUUID();
        UUID otherItemId = UUID.randomUUID();
        List<UUID> listed = List.of(shieldId, otherItemId);
        when(inventoryItemService.findReservedShields(accountId, "chl-1", listed)).thenReturn(List.of(shieldId));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, true, false, listed));

            assertShieldKeptAudit(audit, accountId, "DISAPPROVE");
        }

        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", List.of(otherItemId),
                EVENT_ID, PRODUCER);
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(), any());
    }

    @Test
    void approvedAttemptWithoutHoldDoesNotSpendTheShieldAndAuditsIt() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID shieldId = UUID.randomUUID();
        List<UUID> listed = List.of(shieldId);
        when(inventoryItemService.findReservedShields(accountId, "chl-1", listed)).thenReturn(List.of(shieldId));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.APPROVED, false, false, listed));

            assertShieldKeptAudit(audit, accountId, "APPROVED");
        }

        verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, "chl-1", new BigDecimal("100.00"));
        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", List.of(), EVENT_ID,
                PRODUCER);
    }

    @Test
    void withoutHoldAndWithoutShieldTheListedItemsAreConsumedAndNothingIsAudited() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        List<UUID> listed = List.of(UUID.randomUUID());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, true, false, listed));

            assertThat(audit.lines("SHIELD_KEPT_NO_LIFE_AT_STAKE")).isEmpty();
        }

        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", listed, EVENT_ID, PRODUCER);
    }

    // ---- consumption rule of a boost (tpi-accounting#148) ---------------------------------------

    @Test
    void disapprovedAttemptWithAHoldKeepsAPassOnlyItemAndAuditsIt() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID passOnlyId = UUID.randomUUID();
        UUID otherItemId = UUID.randomUUID();
        List<UUID> listed = List.of(passOnlyId, otherItemId);
        holdExists(accountId, "chl-1");
        when(inventoryItemService.findReservedPassOnlyItems(accountId, "chl-1", listed))
                .thenReturn(List.of(passOnlyId));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, true, false, listed));

            assertPassOnlyKeptAudit(audit, accountId, "1");
        }

        verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, "chl-1",
                LifeResolution.CHALLENGE_FAILED);
        verify(inventoryItemService).anyIsShield(accountId, "chl-1", List.of(otherItemId));
        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", List.of(otherItemId),
                EVENT_ID, PRODUCER);
        assertApplied(EVENT_ID, "chl-1");
    }

    @Test
    void disapprovedAttemptWithoutAHoldKeepsThePassOnlyItemAndTheShield() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID shieldId = UUID.randomUUID();
        UUID passOnlyId = UUID.randomUUID();
        List<UUID> listed = List.of(shieldId, passOnlyId);
        when(inventoryItemService.findReservedPassOnlyItems(accountId, "chl-1", listed))
                .thenReturn(List.of(passOnlyId));
        when(inventoryItemService.findReservedShields(accountId, "chl-1", List.of(shieldId)))
                .thenReturn(List.of(shieldId));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, false, false, listed));

            assertPassOnlyKeptAudit(audit, accountId, "1");
            assertShieldKeptAudit(audit, accountId, "DISAPPROVE");
        }

        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", List.of(), EVENT_ID,
                PRODUCER);
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(), any());
    }

    @Test
    void disapprovedLlmWithAHoldKeepsThePassOnlyItem() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID passOnlyId = UUID.randomUUID();
        List<UUID> listed = List.of(passOnlyId);
        holdExists(accountId, "chl-1");
        when(inventoryItemService.findReservedPassOnlyItems(accountId, "chl-1", listed)).thenReturn(listed);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.LLM, AttemptStatus.DISAPPROVE, false, false, listed));

            assertPassOnlyKeptAudit(audit, accountId, "1");
        }

        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", List.of(), EVENT_ID,
                PRODUCER);
    }

    @Test
    void approvedAttemptSpendsAPassOnlyItemLikeAnyOtherAndNeverLooksForOne() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        List<UUID> listed = List.of(UUID.randomUUID());
        holdExists(accountId, "chl-1");

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.APPROVED, false, false, listed));

            assertThat(audit.lines("BOOST_KEPT_ATTEMPT_DISAPPROVED")).isEmpty();
        }

        verify(inventoryItemService, never()).findReservedPassOnlyItems(any(), any(), any());
        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", listed, EVENT_ID, PRODUCER);
    }

    @Test
    void disapprovedAttemptWithoutPassOnlyItemsSpendsTheListAndAuditsNothing() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        List<UUID> listed = List.of(UUID.randomUUID());
        holdExists(accountId, "chl-1");

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, true, false, listed));

            assertThat(audit.lines("BOOST_KEPT_ATTEMPT_DISAPPROVED")).isEmpty();
        }

        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", listed, EVENT_ID, PRODUCER);
    }

    private static void assertPassOnlyKeptAudit(AuditLogCapture audit, UUID accountId, String items) {
        assertThat(audit.lines("BOOST_KEPT_ATTEMPT_DISAPPROVED")).singleElement().satisfies(line -> {
            var fields = AuditLogCapture.fields(line);
            assertThat(fields).containsEntry("result", "SUCCESS")
                    .containsEntry("accountId", accountId.toString())
                    .containsEntry("reference", "chl-1")
                    .containsEntry("eventId", EVENT_ID)
                    .containsEntry("verdict", "DISAPPROVE")
                    .containsEntry("items", items);
        });
    }

    // ---- the shield acts only on a disapproved attempt with a life at stake ----------------------

    @Test
    void approvedAttemptWithShieldListedDoesNotSpendItAndReleasesTheHoldAsChallengeApproved() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID shieldId = UUID.randomUUID();
        UUID boosterId = UUID.randomUUID();
        List<UUID> listed = List.of(shieldId, boosterId);
        holdExists(accountId, "chl-1");
        when(inventoryItemService.findReservedShields(accountId, "chl-1", listed)).thenReturn(List.of(shieldId));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.APPROVED, false, false, listed));

            assertThat(audit.lines("SHIELD_KEPT_ATTEMPT_APPROVED")).singleElement().satisfies(line ->
                    assertThat(AuditLogCapture.fields(line)).containsEntry("result", "SUCCESS")
                            .containsEntry("accountId", accountId.toString())
                            .containsEntry("reference", "chl-1")
                            .containsEntry("verdict", "APPROVED")
                            .containsEntry("shields", "1"));
            assertThat(audit.lines("SHIELD_KEPT_NO_LIFE_AT_STAKE")).isEmpty();
        }

        InOrder order = inOrder(coinsCreditService, lifeHoldTransactionService, inventoryItemService);
        order.verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, "chl-1", new BigDecimal("100.00"));
        order.verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, "chl-1",
                LifeResolution.CHALLENGE_APPROVED);
        order.verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", List.of(boosterId),
                EVENT_ID, PRODUCER);
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(),
                eq(LifeResolution.SHIELD_APPLIED));
    }

    @Test
    void approvedAttemptWithAShieldReservedButNotListedLeavesItAloneWithoutAudit() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        holdExists(accountId, "chl-1");

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.APPROVED, false, false, List.of()));

            assertThat(audit.lines("SHIELD_KEPT_ATTEMPT_APPROVED")).isEmpty();
        }

        verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, "chl-1",
                LifeResolution.CHALLENGE_APPROVED);
        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", List.of(), EVENT_ID,
                PRODUCER);
    }

    @Test
    void disapprovedAttemptWithAShieldReservedButNotListedLosesTheLifeAndConsumesTheListedItem() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID boosterId = UUID.randomUUID();
        holdExists(accountId, "chl-1");
        when(inventoryItemService.anyIsShield(accountId, "chl-1", List.of(boosterId))).thenReturn(false);

        service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, true, false,
                List.of(boosterId)));

        InOrder order = inOrder(lifeHoldTransactionService, inventoryItemService);
        order.verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, "chl-1",
                LifeResolution.CHALLENGE_FAILED);
        order.verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1",
                List.of(boosterId), EVENT_ID, PRODUCER);
    }

    // ---- LLM never reserves lives: a hold on it is a Motor error ---------------------------------

    @Test
    void disapprovedLlmWithAHoldKeepsTheLifeDoesNotSpendTheShieldAndAuditsTheMismatch() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID shieldId = UUID.randomUUID();
        UUID boosterId = UUID.randomUUID();
        List<UUID> listed = List.of(shieldId, boosterId);
        holdExists(accountId, "chl-1");
        when(inventoryItemService.findReservedShields(accountId, "chl-1", listed)).thenReturn(List.of(shieldId));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.LLM, AttemptStatus.DISAPPROVE, true, false, listed));

            assertFlagMismatch(audit.lines("CHALLENGE_FLAG_MISMATCH"), "LLM_WITH_LIFE_AT_STAKE", accountId);
            assertThat(audit.lines("SHIELD_KEPT_NO_LIFE_AT_STAKE")).hasSize(1);
        }

        verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, "chl-1",
                LifeResolution.CHALLENGE_APPROVED);
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(),
                eq(LifeResolution.CHALLENGE_FAILED));
        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", List.of(boosterId), EVENT_ID,
                PRODUCER);
        verify(inventoryItemService, never()).anyIsShield(any(), any(), any());
        verifyNoInteractions(coinsCreditService, lifeCreditService);
        assertApplied(EVENT_ID, "chl-1");
    }

    @Test
    void approvedLlmWithAHoldAuditsTheMismatchAndSettlesAsAlways() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        holdExists(accountId, "chl-1");

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(
                attempt(ChallengeType.LLM, AttemptStatus.APPROVED, false, false, List.of())));

        // The hold is the error of Motor; the 100.00 of coins is ignored and audited too.
        assertThat(logs).hasSize(2);
        assertFlagMismatch(withReason(logs, "LLM_WITH_LIFE_AT_STAKE"), "LLM_WITH_LIFE_AT_STAKE", accountId);
        assertFlagMismatch(withReason(logs, "COINS_IGNORED_IN_LLM"), "COINS_IGNORED_IN_LLM", accountId);
        verifyNoInteractions(coinsCreditService);
        verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, "chl-1",
                LifeResolution.CHALLENGE_APPROVED);
    }

    private static List<String> withReason(List<String> lines, String reason) {
        return lines.stream().filter(line -> reason.equals(AuditLogCapture.fields(line).get("reason"))).toList();
    }

    // Motor publishes an approved LLM with coins = 0 (XP only): a resolved value, not an invalid amount.
    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "0.0"})
    void approvedLlmWithZeroCoinsSettlesWithoutCreditingAndResolvesItems(String zero) {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID itemId = UUID.randomUUID();

        service.resolveAttempt(command(EVENT_ID, PRODUCER, "stu-1", "crs-1", "chl-1", ChallengeType.LLM,
                AttemptStatus.APPROVED, new BigDecimal(zero), false, List.of(itemId)));

        verifyNoInteractions(coinsCreditService);
        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", List.of(itemId),
                EVENT_ID, PRODUCER);
        assertApplied(EVENT_ID, "chl-1");
    }

    @Test
    void approvedLlmWithZeroCoinsAndAHoldReleasesItAuditsTheMismatchAndDoesNotCredit() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        holdExists(accountId, "chl-1");

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, "stu-1",
                "crs-1", "chl-1", ChallengeType.LLM, AttemptStatus.APPROVED, new BigDecimal("0.00"), false,
                List.of())));

        assertFlagMismatch(logs, "LLM_WITH_LIFE_AT_STAKE", accountId);
        verifyNoInteractions(coinsCreditService);
        verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, "chl-1",
                LifeResolution.CHALLENGE_APPROVED);
        assertApplied(EVENT_ID, "chl-1");
    }

    // A zero configured by the teacher is valid: Motor sends it and nothing is credited.
    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "0.0"})
    void approvedNormalWithZeroCoinsSettlesWithoutCreditingAndResolvesItems(String zero) {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID itemId = UUID.randomUUID();

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, "stu-1",
                "crs-1", "chl-1", ChallengeType.NORMAL, AttemptStatus.APPROVED, new BigDecimal(zero), false,
                List.of(itemId))));

        assertThat(logs).isEmpty();
        verifyNoInteractions(coinsCreditService);
        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", List.of(itemId),
                EVENT_ID, PRODUCER);
        assertApplied(EVENT_ID, "chl-1");
    }

    @Test
    void approvedNormalWithZeroCoinsAndAHoldReleasesItAsApprovedWithoutCrediting() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        holdExists(accountId, "chl-1");

        service.resolveAttempt(command(EVENT_ID, PRODUCER, "stu-1", "crs-1", "chl-1", ChallengeType.NORMAL,
                AttemptStatus.APPROVED, BigDecimal.ZERO, false, List.of()));

        verifyNoInteractions(coinsCreditService);
        verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, "chl-1",
                LifeResolution.CHALLENGE_APPROVED);
        assertApplied(EVENT_ID, "chl-1");
    }

    // No amount at all is not a zero: it goes to the credit, which rejects it.
    @Test
    void approvedNormalWithoutAnAmountGoesToTheCreditAndIsRejected() throws Exception {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        doThrow(new InvalidChallengeCreditAmountException("coinsAwarded must be positive"))
                .when(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, "chl-1", null);

        assertThatCode(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, "stu-1", "crs-1", "chl-1",
                ChallengeType.NORMAL, AttemptStatus.APPROVED, null, false, List.of())))
                .doesNotThrowAnyException();

        verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, "chl-1", null);
        verify(inventoryItemService, never()).resolveReservedItemsForChallenge(any(), any(), any(), any(), any());
        assertRejectionPublished("INVALID_COINS_AWARDED");
    }

    // An LLM only gives XP: a positive or a negative amount is not credited, it is audited, and the rest settles.
    @ParameterizedTest
    @ValueSource(strings = {"100.00", "-5.00"})
    void approvedLlmWithAnAmountOfCoinsDoesNotCreditAuditsItAndResolvesItems(String amount) {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        UUID itemId = UUID.randomUUID();

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, "stu-1",
                "crs-1", "chl-1", ChallengeType.LLM, AttemptStatus.APPROVED, new BigDecimal(amount), false,
                List.of(itemId))));

        assertFlagMismatch(logs, "COINS_IGNORED_IN_LLM", accountId);
        assertThat(AuditLogCapture.fields(logs.get(0))).containsEntry("coins", amount);
        verifyNoInteractions(coinsCreditService);
        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", List.of(itemId),
                EVENT_ID, PRODUCER);
        assertApplied(EVENT_ID, "chl-1");
    }

    @Test
    void approvedLlmWithZeroCoinsLeavesNoCoinsLine() {
        lockAccountForAbort(EVENT_ID);

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, "stu-1",
                "crs-1", "chl-1", ChallengeType.LLM, AttemptStatus.APPROVED, BigDecimal.ZERO, false, List.of())));

        assertThat(logs).isEmpty();
    }

    @Test
    void approvedLlmWithoutAnAmountOfCoinsIsSettledAndLeavesNoCoinsLine() {
        lockAccountForAbort(EVENT_ID);

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, "stu-1",
                "crs-1", "chl-1", ChallengeType.LLM, AttemptStatus.APPROVED, null, false, List.of())));

        assertThat(logs).isEmpty();
        verifyNoInteractions(coinsCreditService);
        assertApplied(EVENT_ID, "chl-1");
    }

    @Test
    void disapprovedLlmWithoutAHoldIsTheNormalCaseAndAuditsNothing() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        List<UUID> listed = List.of(UUID.randomUUID());

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(
                attempt(ChallengeType.LLM, AttemptStatus.DISAPPROVE, true, false, listed)));

        assertThat(logs).isEmpty();
        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, "chl-1", listed, EVENT_ID, PRODUCER);
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(), any());
        assertApplied(EVENT_ID, "chl-1");
    }

    // ---- audit and metric of every closure ---------------------------------------------------

    @Test
    void everySettledClosureLeavesAnAuditLineAndAMetricWithItsOutcome() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        holdExists(accountId, "chl-1");

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.APPROVED, false, false, List.of()));

            assertAppliedAudit(audit, accountId, "approved");
        }
        assertCounted("approved", "none");
    }

    @Test
    void aDisapprovedClosureIsAuditedAndCountedAsDisapproved() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        holdExists(accountId, "chl-1");

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, true, false, List.of()));

            assertAppliedAudit(audit, accountId, "disapproved");
        }
        assertCounted("disapproved", "none");
    }

    @Test
    void recoveryClosuresAreAuditedAndCountedAsRecoveredOrRecoveryFailed() {
        UUID accountId = lockAccountForAbort(EVENT_ID);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.LIVES, AttemptStatus.APPROVED, false, true, List.of()));
            service.resolveAttempt(attempt(ChallengeType.LIVES, AttemptStatus.DISAPPROVE, false, false, List.of()));

            assertThat(audit.lines("LIQUIDATION_APPLIED")).hasSize(2)
                    .anySatisfy(line -> assertThat(AuditLogCapture.fields(line)).containsEntry("outcome", "recovered"))
                    .anySatisfy(line -> assertThat(AuditLogCapture.fields(line))
                            .containsEntry("outcome", "recovery_failed"))
                    .allSatisfy(line -> assertThat(AuditLogCapture.fields(line))
                            .containsEntry("accountId", accountId.toString()));
        }
        assertCounted("recovered", "none");
        assertCounted("recovery_failed", "none");
    }

    @Test
    void anAbortIsAuditedAndCountedAsAborted() {
        UUID accountId = lockAccountForAbort("evt-abort-9");
        when(lifeHoldTransactionService.findLifeHold(accountId, "chl-1")).thenReturn(Optional.empty());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAbortedAttempt(new ChallengeAbortCommand("evt-abort-9", PRODUCER, "stu-1", "crs-1",
                    "chl-1"));

            assertThat(audit.lines("LIQUIDATION_APPLIED")).singleElement().satisfies(line ->
                    assertThat(AuditLogCapture.fields(line)).containsEntry("result", "SUCCESS")
                            .containsEntry("actorType", "SERVICE")
                            .containsEntry("actor", PRODUCER)
                            .containsEntry("eventId", "evt-abort-9")
                            .containsEntry("outcome", "aborted"));
        }
        assertCounted("aborted", "none");
    }

    @Test
    void aRejectionIsAuditedWithItsReasonAndCountedAsRejected() throws Exception {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        when(accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1")))
                .thenThrow(new AccountNotFoundException("stu-1", "crs-1"));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.APPROVED, false, false, List.of()));

            assertThat(audit.lines("LIQUIDATION_REJECTED")).singleElement().satisfies(line ->
                    assertThat(AuditLogCapture.fields(line)).containsEntry("result", "REJECTED")
                            .containsEntry("reason", "ACCOUNT_NOT_FOUND")
                            .containsEntry("actorType", "SERVICE")
                            .containsEntry("actor", PRODUCER)
                            .containsEntry("reference", "chl-1")
                            .containsEntry("eventId", EVENT_ID));
            assertThat(audit.lines("LIQUIDATION_APPLIED")).isEmpty();
        }
        assertCounted("rejected", "account_not_found");
        assertRejectionPublished("ACCOUNT_NOT_FOUND");
    }

    @Test
    void anInvalidPayloadRejectionIsAuditedAndCounted() {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.rejectInvalidPayload(new ChallengeInvalidPayloadCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1",
                    "chl-1", List.of("resources")));

            assertThat(audit.lines("LIQUIDATION_REJECTED")).singleElement().satisfies(line ->
                    assertThat(AuditLogCapture.fields(line)).containsEntry("reason", "INVALID_PAYLOAD"));
        }
        assertCounted("rejected", "invalid_payload");
    }

    @Test
    void aRepeatedEventIdLeavesNoAuditLineNoMetricAndNoEvent() {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(0);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.APPROVED, false, false, List.of()));

            assertThat(audit.lines("LIQUIDATION_APPLIED")).isEmpty();
            assertThat(audit.lines("LIQUIDATION_REJECTED")).isEmpty();
        }
        assertThat(meters.find(ChallengeLiquidationMetrics.LIQUIDATION).counters()).allMatch(c -> c.count() == 0);
        verifyNoInteractions(outboxEventPort);
    }

    @Test
    void aTechnicalFailureLeavesNoAppliedEventAuditLineOrMetric() {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        holdExists(accountId, "chl-1");
        doThrow(new IllegalStateException("la base no responde")).when(inventoryItemService)
                .resolveReservedItemsForChallenge(any(), any(), any(), any(), any());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThatThrownBy(() -> service.resolveAttempt(
                    attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, true, false, List.of())))
                    .isInstanceOf(IllegalStateException.class);

            assertThat(audit.lines("LIQUIDATION_APPLIED")).isEmpty();
        }
        assertThat(meters.find(ChallengeLiquidationMetrics.LIQUIDATION).counters()).allMatch(c -> c.count() == 0);
        verifyNoInteractions(outboxEventPort);
    }

    private static void assertAppliedAudit(AuditLogCapture audit, UUID accountId, String outcome) {
        assertThat(audit.lines("LIQUIDATION_APPLIED")).singleElement().satisfies(line ->
                assertThat(AuditLogCapture.fields(line)).containsEntry("result", "SUCCESS")
                        .containsEntry("actorType", "SERVICE")
                        .containsEntry("actor", PRODUCER)
                        .containsEntry("accountId", accountId.toString())
                        .containsEntry("reference", "chl-1")
                        .containsEntry("eventId", EVENT_ID)
                        .containsEntry("outcome", outcome));
    }

    private void assertCounted(String result, String reason) {
        assertThat(meters.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", result).tag("reason", reason)
                .counter().count()).isEqualTo(1.0);
    }

    // ---- addLive is only checked: the verdict decides the recovery ---------------------------

    @Test
    void approvedRecoveryWithAddLiveFalseAuditsAndStillCreditsTheLife() {
        UUID accountId = lockAccountForAbort(EVENT_ID);

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(
                attempt(ChallengeType.LIVES, AttemptStatus.APPROVED, false, false, List.of())));

        assertFlagMismatch(logs, "ADD_LIVE_FALSE_IN_APPROVED_RECOVERY", accountId);
        verify(lifeCreditService).applyRecoveryCredit(EVENT_ID, accountId, "chl-1");
    }

    @Test
    void approvedRecoveryWithAddLiveTrueDoesNotAudit() {
        UUID accountId = lockAccountForAbort(EVENT_ID);

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(
                attempt(ChallengeType.LIVES, AttemptStatus.APPROVED, false, true, List.of())));

        assertThat(logs).isEmpty();
        verify(lifeCreditService).applyRecoveryCredit(EVENT_ID, accountId, "chl-1");
    }

    @Test
    void disapprovedRecoveryWithAddLiveTrueAuditsAndCreditsNothing() {
        UUID accountId = lockAccountForAbort(EVENT_ID);

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(
                attempt(ChallengeType.LIVES, AttemptStatus.DISAPPROVE, false, true, List.of())));

        assertFlagMismatch(logs, "ADD_LIVE_TRUE_IN_DISAPPROVED_RECOVERY", accountId);
        verifyNoInteractions(lifeCreditService);
    }

    @Test
    void normalAttemptWithAddLiveTrueAuditsAndSettlesAsAlways() {
        UUID accountId = lockAccountForAbort(EVENT_ID);

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(
                attempt(ChallengeType.NORMAL, AttemptStatus.APPROVED, false, true, List.of())));

        assertFlagMismatch(logs, "ADD_LIVE_TRUE_IN_NORMAL_ATTEMPT", accountId);
        verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, "chl-1", new BigDecimal("100.00"));
        verifyNoInteractions(lifeCreditService);
    }

    /** Command with addLive absent, which the handler reads as false. */
    private static ChallengeAttemptCommand command(String eventId, String producer, String studentId,
                                                   String courseId, String challengeId, ChallengeType type,
                                                   AttemptStatus verdict, BigDecimal coins, boolean substractLife,
                                                   List<UUID> itemIds) {
        return new ChallengeAttemptCommand(eventId, producer, studentId, courseId, challengeId, type, verdict,
                coins, substractLife, itemIds, false, List.of(), BigDecimal.ZERO, false);
    }

    private static ChallengeAttemptCommand attempt(ChallengeType type, AttemptStatus verdict,
                                                   boolean substractLife, boolean addLife, List<UUID> itemIds) {
        // A recovery (LIVES) carries no coins: with them the settlement audits COINS_IGNORED_IN_LIVES.
        boolean pays = verdict == AttemptStatus.APPROVED && type != ChallengeType.LIVES;
        BigDecimal coins = pays ? new BigDecimal("100.00") : BigDecimal.ZERO;
        return new ChallengeAttemptCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1", "chl-1", type, verdict, coins,
                substractLife, itemIds, addLife, List.of(), BigDecimal.ZERO, false);
    }

    private static void assertFlagMismatch(List<String> lines, String reason, UUID accountId) {
        assertThat(lines).singleElement().satisfies(line -> {
            var fields = AuditLogCapture.fields(line);
            assertThat(fields).containsEntry("result", "SUCCESS")
                    .containsEntry("reason", reason)
                    .containsEntry("accountId", accountId.toString())
                    .containsEntry("reference", "chl-1")
                    .containsEntry("eventId", EVENT_ID);
        });
    }

    private static void assertShieldKeptAudit(AuditLogCapture audit, UUID accountId, String verdict) {
        assertThat(audit.lines("SHIELD_KEPT_NO_LIFE_AT_STAKE")).singleElement().satisfies(line -> {
            var fields = AuditLogCapture.fields(line);
            assertThat(fields).containsEntry("result", "SUCCESS")
                    .containsEntry("accountId", accountId.toString())
                    .containsEntry("reference", "chl-1")
                    .containsEntry("verdict", verdict)
                    .containsEntry("shields", "1");
        });
    }

    // ---- without a hold: the attempt started with lifeAtStake = false -----------------------

    @Test
    void approvedAttemptWithoutHoldCreditsCoinsAndResolvesTheItemsButNotTheLife() {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        BigDecimal coinsAwarded = new BigDecimal("100.00");
        List<UUID> consumedItemIds = List.of(UUID.randomUUID());
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        when(lifeHoldTransactionService.findLifeHold(accountId, challengeId)).thenReturn(Optional.empty());

        service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId, challengeId,
                ChallengeType.NORMAL, AttemptStatus.APPROVED, coinsAwarded, false, consumedItemIds));

        InOrder order = inOrder(coinsCreditService, inventoryItemService);
        order.verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, challengeId, coinsAwarded);
        order.verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, challengeId,
                consumedItemIds, EVENT_ID, PRODUCER);
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(), any());
        // The shield only decides how the life hold is released: without a hold there is nothing to decide.
        verify(inventoryItemService, never()).anyIsShield(any(), any(), any());
        // Settled, not rejected: the idempotency was registered once, at the start.
        verify(idempotencyPort, times(1)).registerIfAbsent(eq(EVENT_ID), any(), any());
        verifyNoInteractions(lifeCreditService);
        assertApplied(EVENT_ID, "chl-1");
    }

    @Test
    void approvedAttemptWithoutHoldDiscardsSubstractLifeWithoutAudit() {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        BigDecimal coinsAwarded = new BigDecimal("100.00");
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        when(lifeHoldTransactionService.findLifeHold(accountId, challengeId)).thenReturn(Optional.empty());

        List<String> logs = captureFlagAudit(() -> service.resolveAttempt(
                command(EVENT_ID, PRODUCER, studentId, courseId, challengeId,
                        ChallengeType.NORMAL, AttemptStatus.APPROVED, coinsAwarded, true, List.of())));

        // substractLife only means something when the life was reserved.
        assertThat(logs).isEmpty();
        verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, challengeId, coinsAwarded);
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(), any());
    }

    @Test
    void disapprovedAttemptWithoutHoldOnlyResolvesTheItemsAndDebitsNoLife() {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        UUID accountId = UUID.randomUUID();
        List<UUID> consumedItemIds = List.of(UUID.randomUUID());

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        when(lifeHoldTransactionService.findLifeHold(accountId, challengeId)).thenReturn(Optional.empty());

        // Motor sends substract_live = true on every disapproved NORMAL/LLM: without a hold it is discarded.
        service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId, challengeId,
                ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, BigDecimal.ZERO, true, consumedItemIds));

        verify(inventoryItemService).resolveReservedItemsForChallenge(accountId, challengeId, consumedItemIds,
                EVENT_ID, PRODUCER);
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(), any());
        verify(idempotencyPort, times(1)).registerIfAbsent(eq(EVENT_ID), any(), any());
        verifyNoInteractions(coinsCreditService, lifeCreditService);
        assertApplied(EVENT_ID, "chl-1");
    }

    @Test
    void approvedAttemptWithAHoldNoLongerPendingIsStillRejected() throws Exception {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        holdExists(accountId, challengeId);
        when(inventoryItemService.anyIsShield(accountId, challengeId, List.of())).thenReturn(false);
        doThrow(new LifeHoldInvalidStateException(UUID.randomUUID(), LifeHoldStatus.COMMITTED))
                .when(lifeHoldTransactionService)
                .resolveLifeHold(EVENT_ID, accountId, challengeId, LifeResolution.CHALLENGE_APPROVED);

        assertThatCode(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId,
                courseId, challengeId, ChallengeType.NORMAL, AttemptStatus.APPROVED, new BigDecimal("50.00"), false,
                List.of())))
                .doesNotThrowAnyException();

        // An existing hold, in any state, is resolved as always: only the absence of one skips the life.
        verify(inventoryItemService, never()).resolveReservedItemsForChallenge(any(), any(), any(), any(), any());
        assertRejectionPublished("LIFE_HOLD_INVALID_STATE");
    }

    @Test
    void recoveryChallengeApprovedCallsApplyRecoveryCreditOnly() {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-999";
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);

        service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId, challengeId,
                ChallengeType.LIVES, AttemptStatus.APPROVED, BigDecimal.ZERO, false, List.of()));

        verify(lifeCreditService).applyRecoveryCredit(EVENT_ID, accountId, challengeId);
        verifyNoInteractions(coinsCreditService);
        verifyRecoveryOnlyChecksReservations(accountId, challengeId);
        assertApplied(EVENT_ID, "chl-999");
    }

    @Test
    void recoveryChallengeDisapprovedLocksAccountButInvokesNoCredit() {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-999";
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);

        service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId, challengeId,
                ChallengeType.LIVES, AttemptStatus.DISAPPROVE, BigDecimal.ZERO, false, List.of()));

        verify(accountAccessService).lockByKey(new AccountKey(studentId, courseId));
        verifyNoInteractions(coinsCreditService, lifeCreditService);
        verifyRecoveryOnlyChecksReservations(accountId, challengeId);
        assertApplied(EVENT_ID, "chl-999");
    }

    // #515, HOLD-01: a recovery only looks for a hold and reserved items to release.
    private void verifyRecoveryOnlyChecksReservations(UUID accountId, String challengeId) {
        verify(lifeHoldTransactionService).findLifeHold(accountId, challengeId);
        verify(inventoryItemService).releaseReservedItemsForChallenge(accountId, challengeId);
        verifyNoMoreInteractions(lifeHoldTransactionService, inventoryItemService);
    }

    @Test
    void aHoldThatVanishesAfterBeingReadIsStillRejectedAsNotFoundWithoutPropagating() throws Exception {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        BigDecimal coinsAwarded = new BigDecimal("100.00");
        List<UUID> consumedItemIds = List.of();
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        holdExists(accountId, challengeId);
        when(inventoryItemService.anyIsShield(accountId, challengeId, consumedItemIds)).thenReturn(false);
        doThrow(new LifeHoldNotFoundException(accountId, challengeId))
                .when(lifeHoldTransactionService)
                .resolveLifeHold(EVENT_ID, accountId, challengeId, LifeResolution.CHALLENGE_APPROVED);

        assertThatCode(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId,
                challengeId, ChallengeType.NORMAL, AttemptStatus.APPROVED, coinsAwarded, false, consumedItemIds)))
                .doesNotThrowAnyException();

        // registerIfAbsent: una vez al entrar, otra vez para publicar el rechazo.
        verify(idempotencyPort, times(2)).registerIfAbsent(eq(EVENT_ID), any(), any());
        verify(inventoryItemService, never()).resolveReservedItemsForChallenge(any(), any(), any(), any(), any());

        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxEventPort).append(captor.capture());
        OutboxMessage message = captor.getValue();
        assertThat(message.getEventType()).isEqualTo("LIQUIDATION_REJECTED");
        assertThat(message.getEventId()).isNotEqualTo(EVENT_ID);
        JsonNode payload = objectMapper.readTree(message.getPayload());
        assertThat(payload.get("correlation_id").asText()).isEqualTo(EVENT_ID);
        assertThat(payload.get("student_id").asText()).isEqualTo(studentId);
        assertThat(payload.get("course_id").asText()).isEqualTo(courseId);
        assertThat(payload.get("attempt_id").asText()).isEqualTo(challengeId);
        assertThat(payload.get("reason").asText()).isEqualTo("LIFE_HOLD_NOT_FOUND");
    }

    @Test
    void lifeHoldInvalidStateOnDisapprovedAttemptPublishesLiquidationRejected() throws Exception {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        UUID accountId = UUID.randomUUID();
        List<UUID> consumedItemIds = List.of();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        holdExists(accountId, challengeId);
        doThrow(new LifeHoldInvalidStateException(UUID.randomUUID(), LifeHoldStatus.RELEASED))
                .when(lifeHoldTransactionService)
                .resolveLifeHold(EVENT_ID, accountId, challengeId, LifeResolution.CHALLENGE_FAILED);

        assertThatCode(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId,
                challengeId, ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, BigDecimal.ZERO, true,
                consumedItemIds)))
                .doesNotThrowAnyException();

        assertRejectionPublished("LIFE_HOLD_INVALID_STATE");
    }

    @Test
    void accountNotFoundWhenLockingAccountPublishesLiquidationRejected() throws Exception {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId)))
                .thenThrow(new AccountNotFoundException(studentId, courseId));

        assertThatCode(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId,
                challengeId, ChallengeType.NORMAL, AttemptStatus.APPROVED, new BigDecimal("50.00"), false,
                List.of())))
                .doesNotThrowAnyException();

        verifyNoInteractions(coinsCreditService, lifeHoldTransactionService, inventoryItemService,
                lifeCreditService);
        assertRejectionPublished("ACCOUNT_NOT_FOUND");
    }

    @Test
    void accountInactiveFromCoinsCreditPublishesLiquidationRejected() throws Exception {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        doThrow(new AccountInactiveException(accountId))
                .when(coinsCreditService)
                .applyChallengeCredit(EVENT_ID, accountId, challengeId, new BigDecimal("50.00"));

        assertThatCode(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId,
                challengeId, ChallengeType.NORMAL, AttemptStatus.APPROVED, new BigDecimal("50.00"), false,
                List.of())))
                .doesNotThrowAnyException();

        verify(inventoryItemService, never()).resolveReservedItemsForChallenge(any(), any(), any(), any(), any());
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(), any());
        verifyNoInteractions(lifeCreditService);
        assertRejectionPublished("ACCOUNT_INACTIVE");
    }

    @Test
    void invalidCoinsAwardedPublishesLiquidationRejected() throws Exception {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        UUID accountId = UUID.randomUUID();
        BigDecimal coinsAwarded = new BigDecimal("-5.00");

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        doThrow(new InvalidChallengeCreditAmountException("coinsAwarded must be positive"))
                .when(coinsCreditService)
                .applyChallengeCredit(EVENT_ID, accountId, challengeId, coinsAwarded);

        assertThatCode(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId,
                challengeId, ChallengeType.NORMAL, AttemptStatus.APPROVED, coinsAwarded, false, List.of())))
                .doesNotThrowAnyException();

        verify(inventoryItemService, never()).resolveReservedItemsForChallenge(any(), any(), any(), any(), any());
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(), any());
        verifyNoInteractions(lifeCreditService);
        assertRejectionPublished("INVALID_COINS_AWARDED");
    }

    @Test
    void anAttemptThatAlreadyCreditedPublishesLiquidationRejectedAsAttemptAlreadySettled() throws Exception {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        // With a hold still in the way, the already-credited check wins over LIFE_HOLD_INVALID_STATE.
        when(lifeHoldTransactionService.findLifeHold(accountId, challengeId))
                .thenReturn(Optional.of(hold(accountId)));
        doThrow(new ChallengeCreditAlreadyAppliedException(accountId, challengeId))
                .when(coinsCreditService)
                .applyChallengeCredit(EVENT_ID, accountId, challengeId, new BigDecimal("50.00"));

        assertThatCode(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId,
                challengeId, ChallengeType.NORMAL, AttemptStatus.APPROVED, new BigDecimal("50.00"), false,
                List.of())))
                .doesNotThrowAnyException();

        verify(inventoryItemService, never()).resolveReservedItemsForChallenge(any(), any(), any(), any(), any());
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(), any());
        verifyNoInteractions(lifeCreditService);
        assertRejectionPublished("ATTEMPT_ALREADY_SETTLED");
        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxEventPort).append(captor.capture());
        assertThat(objectMapper.readTree(captor.getValue().getPayload()).has("invalid_fields")).isFalse();
    }

    @Test
    void unmappedTechnicalFailurePropagatesWithoutPublishingRejection() {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        doThrow(new IllegalStateException("la base no responde"))
                .when(coinsCreditService)
                .applyChallengeCredit(EVENT_ID, accountId, challengeId, new BigDecimal("50.00"));

        assertThatThrownBy(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId,
                        courseId, challengeId, ChallengeType.NORMAL, AttemptStatus.APPROVED,
                        new BigDecimal("50.00"), false, List.of())))
                .isInstanceOf(IllegalStateException.class);

        verify(outboxEventPort, never()).append(any());
        // registerIfAbsent solo se llamó una vez: nunca se intentó publicar un rechazo.
        verify(idempotencyPort, times(1)).registerIfAbsent(eq(EVENT_ID), any(), any());
    }

    @Test
    void duplicateRejectionIsNotPublishedTwice() {
        String studentId = "stu-1";
        String courseId = "crs-1";
        String challengeId = "chl-1";
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1, 0);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);
        holdExists(accountId, challengeId);
        when(inventoryItemService.anyIsShield(any(), any(), any())).thenReturn(false);
        doThrow(new LifeHoldNotFoundException(accountId, challengeId))
                .when(lifeHoldTransactionService)
                .resolveLifeHold(EVENT_ID, accountId, challengeId, LifeResolution.CHALLENGE_APPROVED);

        assertThatCode(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId,
                challengeId, ChallengeType.NORMAL, AttemptStatus.APPROVED, new BigDecimal("50.00"), false,
                List.of())))
                .doesNotThrowAnyException();

        verify(outboxEventPort, never()).append(any());
    }

    @Test
    void anInvalidPayloadIsRejectedWithItsInvalidFieldsWithoutTouchingAnyCollaborator() throws Exception {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);

        service.rejectInvalidPayload(new ChallengeInvalidPayloadCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1",
                "att-1", List.of("resources")));

        // Detected before the database: neither the account nor the hold nor any collaborator is read.
        verifyNoInteractions(accountAccessService, coinsCreditService, lifeHoldTransactionService,
                inventoryItemService, lifeCreditService);
        verify(idempotencyPort).registerIfAbsent(EVENT_ID, "CHALLENGE_COMPLETED", PRODUCER);
        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxEventPort).append(captor.capture());
        OutboxMessage message = captor.getValue();
        assertThat(message.getEventType()).isEqualTo("LIQUIDATION_REJECTED");
        assertThat(message.getAggregateId()).isEqualTo("att-1");
        assertThat(message.getPartitionKey()).isEqualTo("stu-1:crs-1");
        JsonNode payload = objectMapper.readTree(message.getPayload());
        assertThat(payload.get("correlation_id").asText()).isEqualTo(EVENT_ID);
        assertThat(payload.get("reason").asText()).isEqualTo("INVALID_PAYLOAD");
        assertThat(payload.get("invalid_fields")).hasSize(1);
        assertThat(payload.get("invalid_fields").get(0).asText()).isEqualTo("resources");
    }

    @Test
    void anInvalidPayloadRejectionIsNotPublishedTwice() {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(0);

        service.rejectInvalidPayload(new ChallengeInvalidPayloadCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1",
                "att-1", List.of("resources")));

        verify(outboxEventPort, never()).append(any());
    }

    @Test
    void aClosureThatRanOutOfRetriesAnswersATechnicalFailureWithoutRegisteringItsEventId() throws Exception {
        service.rejectClosureTechnicalFailure(new ar.edu.utn.frc.tup.p4.dtos.challenges
                .ChallengeTechnicalFailureCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1", "att-1", null));

        // Motor resends the closure with this event_id: registering it would drop it.
        verifyNoInteractions(idempotencyPort, accountAccessService, coinsCreditService,
                lifeHoldTransactionService, inventoryItemService, lifeCreditService);
        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxEventPort).append(captor.capture());
        OutboxMessage message = captor.getValue();
        assertThat(message.getEventType()).isEqualTo("LIQUIDATION_REJECTED");
        assertThat(message.getPartitionKey()).isEqualTo("stu-1:crs-1");
        JsonNode payload = objectMapper.readTree(message.getPayload());
        assertThat(payload.get("correlation_id").asText()).isEqualTo(EVENT_ID);
        assertThat(payload.get("attempt_id").asText()).isEqualTo("att-1");
        assertThat(payload.get("reason").asText()).isEqualTo("TECHNICAL_FAILURE");
        assertThat(payload.has("invalid_fields")).isFalse();
    }

    @Test
    void theAnswerToATechnicalFailureCanBePublishedForTheSameEventIdAgain() {
        ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeTechnicalFailureCommand command =
                new ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeTechnicalFailureCommand(EVENT_ID, PRODUCER,
                        "stu-1", "crs-1", "att-1", null);

        service.rejectClosureTechnicalFailure(command);
        service.rejectClosureTechnicalFailure(command);

        verify(outboxEventPort, times(2)).append(any());
    }

    @Test
    void theOtherRejectionsDoNotCarryInvalidFields() throws Exception {
        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        when(accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1")))
                .thenThrow(new AccountNotFoundException("stu-1", "crs-1"));

        service.resolveAttempt(command(EVENT_ID, PRODUCER, "stu-1", "crs-1", "chl-1",
                ChallengeType.NORMAL, AttemptStatus.APPROVED, new BigDecimal("50.00"), false, List.of()));

        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxEventPort).append(captor.capture());
        // The field exists only for INVALID_PAYLOAD: the contract of every other reason stays as it was.
        assertThat(objectMapper.readTree(captor.getValue().getPayload()).has("invalid_fields")).isFalse();
    }

    @Test
    void redeliveryOfSameAbortedEventIdDoesNotInvokeAnyCollaborator() {
        String abortedEventId = "evt-abort-1";
        when(idempotencyPort.registerIfAbsent(eq(abortedEventId), any(), any())).thenReturn(0);

        service.resolveAbortedAttempt(new ChallengeAbortCommand(abortedEventId, PRODUCER, "stu-1", "crs-1", "chl-1"));

        verifyNoInteractions(accountAccessService, lifeHoldTransactionService,
                inventoryItemService);
    }

    @Test
    void abortedAttemptWithPendingHoldDelegatesToReleaseForChallengeCancellation() {
        UUID accountId = lockAccountForAbort("evt-abort-2");
        when(lifeHoldTransactionService.findLifeHold(accountId, "chl-1"))
                .thenReturn(Optional.of(hold(accountId)));

        service.resolveAbortedAttempt(new ChallengeAbortCommand("evt-abort-2", PRODUCER, "stu-1", "crs-1", "chl-1"));

        InOrder order = inOrder(accountAccessService, lifeHoldTransactionService);
        order.verify(accountAccessService).lockByKey(new AccountKey("stu-1", "crs-1"));
        order.verify(lifeHoldTransactionService).releaseForChallengeCancellation(accountId, "chl-1");
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(), any());
        verifyNoInteractions(inventoryItemService, coinsCreditService, lifeCreditService);
        assertApplied("evt-abort-2", "chl-1");
    }

    @Test
    void abortedAttemptWithoutAnyHoldOnlyReleasesReservedItems() {
        UUID accountId = lockAccountForAbort("evt-abort-3");
        when(lifeHoldTransactionService.findLifeHold(accountId, "chl-1")).thenReturn(Optional.empty());

        service.resolveAbortedAttempt(new ChallengeAbortCommand("evt-abort-3", PRODUCER, "stu-1", "crs-1", "chl-1"));

        verify(inventoryItemService).releaseReservedItemsForChallenge(accountId, "chl-1");
        // Only the read of the hold: nothing is released or resolved when there is no PENDING hold.
        verify(lifeHoldTransactionService).findLifeHold(accountId, "chl-1");
        verifyNoMoreInteractions(lifeHoldTransactionService);
        verifyNoInteractions(coinsCreditService, lifeCreditService);
        assertApplied("evt-abort-3", "chl-1");
    }

    @Test
    void abortedAttemptWithHoldNoLongerPendingAndNoRegisteredClosureOnlyReleasesReservedItems() {
        // Only an attempt closed before challenge_settlements existed gets here: the registry did not reject it.
        UUID accountId = lockAccountForAbort("evt-abort-4");
        LifeHoldEntity released = hold(accountId);
        released.release(LifeHoldReleaseReason.CHALLENGE_ABORTED, "00000000-0000-0000-0000-000000000000");
        when(lifeHoldTransactionService.findLifeHold(accountId, "chl-1")).thenReturn(Optional.of(released));

        service.resolveAbortedAttempt(new ChallengeAbortCommand("evt-abort-4", PRODUCER, "stu-1", "crs-1", "chl-1"));

        verify(inventoryItemService).releaseReservedItemsForChallenge(accountId, "chl-1");
        // Only the read of the hold: nothing is released or resolved when there is no PENDING hold.
        verify(lifeHoldTransactionService).findLifeHold(accountId, "chl-1");
        verifyNoMoreInteractions(lifeHoldTransactionService);
        verifyNoInteractions(coinsCreditService, lifeCreditService);
        assertApplied("evt-abort-4", "chl-1");
    }

    @Test
    void abortedAttemptOfUnknownAccountPublishesLiquidationRejected() throws Exception {
        when(idempotencyPort.registerIfAbsent(eq("evt-abort-5"), any(), any())).thenReturn(1);
        when(accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1")))
                .thenThrow(new AccountNotFoundException("stu-1", "crs-1"));

        assertThatCode(() -> service.resolveAbortedAttempt(
                new ChallengeAbortCommand("evt-abort-5", PRODUCER, "stu-1", "crs-1", "chl-1")))
                .doesNotThrowAnyException();

        verifyNoInteractions(lifeHoldTransactionService, inventoryItemService);
        assertRejectionPublished("ACCOUNT_NOT_FOUND");
        // La idempotencia del rechazo se registra con el eventType de la anulación, no con el de la liquidación.
        verify(idempotencyPort, times(2)).registerIfAbsent(eq("evt-abort-5"), eq("CHALLENGE_ABORTED"), any());
    }

    @Test
    void abortedAttemptOfInactiveAccountPublishesLiquidationRejectedAndReleasesNothing() throws Exception {
        UUID accountId = lockAccountForAbort("evt-abort-6");
        StudentAccount account = accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1"));
        doThrow(new AccountInactiveException(accountId)).when(account).requireActive();

        assertThatCode(() -> service.resolveAbortedAttempt(
                new ChallengeAbortCommand("evt-abort-6", PRODUCER, "stu-1", "crs-1", "chl-1")))
                .doesNotThrowAnyException();

        verifyNoInteractions(lifeHoldTransactionService, inventoryItemService);
        assertRejectionPublished("ACCOUNT_INACTIVE");
    }

    @Test
    void abortedAttemptRejectionIsNotPublishedTwice() {
        when(idempotencyPort.registerIfAbsent(eq("evt-abort-7"), any(), any())).thenReturn(1, 0);
        when(accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1")))
                .thenThrow(new AccountNotFoundException("stu-1", "crs-1"));

        assertThatCode(() -> service.resolveAbortedAttempt(
                new ChallengeAbortCommand("evt-abort-7", PRODUCER, "stu-1", "crs-1", "chl-1")))
                .doesNotThrowAnyException();

        verify(outboxEventPort, never()).append(any());
    }

    @Test
    void abortedAttemptFailureThatIsNotAboutTheAccountPropagatesWithoutPublishingRejection() {
        UUID accountId = lockAccountForAbort("evt-abort-8");
        when(lifeHoldTransactionService.findLifeHold(accountId, "chl-1"))
                .thenReturn(Optional.of(hold(accountId)));
        doThrow(new LifeHoldInvalidStateException(UUID.randomUUID(), LifeHoldStatus.RELEASED))
                .when(lifeHoldTransactionService).releaseForChallengeCancellation(accountId, "chl-1");

        // Solo cuenta inexistente o inactiva se rechaza: un hold que cambió de estado es un fallo técnico.
        assertThatThrownBy(() -> service.resolveAbortedAttempt(
                new ChallengeAbortCommand("evt-abort-8", PRODUCER, "stu-1", "crs-1", "chl-1")))
                .isInstanceOf(LifeHoldInvalidStateException.class);

        verify(outboxEventPort, never()).append(any());
    }

    @Test
    void inactiveAccountDetectedAtLockPublishesLiquidationRejectedBeforeAnyCollaborator() throws Exception {
        String studentId = "stu-1";
        String courseId = "crs-1";
        UUID accountId = UUID.randomUUID();

        when(idempotencyPort.registerIfAbsent(eq(EVENT_ID), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        doThrow(new AccountInactiveException(accountId)).when(account).requireActive();
        when(accountAccessService.lockByKey(new AccountKey(studentId, courseId))).thenReturn(account);

        assertThatCode(() -> service.resolveAttempt(command(EVENT_ID, PRODUCER, studentId, courseId,
                "chl-1", ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, BigDecimal.ZERO, false, List.of())))
                .doesNotThrowAnyException();

        verifyNoInteractions(coinsCreditService, lifeHoldTransactionService, inventoryItemService,
                lifeCreditService);
        assertRejectionPublished("ACCOUNT_INACTIVE");
    }

    // ---- a second closure of the same attempt, with another eventId (challenge_settlements) -----

    /** Every CHALLENGE_COMPLETED: type x verdict x how the first closure ended x with or without hold. */
    static Stream<Arguments> secondCompletedClosures() {
        Stream.Builder<Arguments> cases = Stream.builder();
        for (ChallengeType type : ChallengeType.values()) {
            for (AttemptStatus verdict : AttemptStatus.values()) {
                for (boolean firstAborted : new boolean[] {false, true}) {
                    for (boolean withHold : new boolean[] {false, true}) {
                        cases.add(Arguments.of(type, verdict, firstAborted, withHold));
                    }
                }
            }
        }
        return cases.build();
    }

    /** Every CHALLENGE_ABORTED: how the first closure ended x with or without hold. */
    static Stream<Arguments> secondAborts() {
        return Stream.of(Arguments.of(false, false), Arguments.of(false, true),
                Arguments.of(true, false), Arguments.of(true, true));
    }

    @ParameterizedTest(name = "{0} {1}, first closure aborted: {2}, with hold: {3}")
    @MethodSource("secondCompletedClosures")
    void aSecondCompletedClosureIsRejectedByTheRegistryBeforeAnyCollaborator(ChallengeType type,
            AttemptStatus verdict, boolean firstAborted, boolean withHold) throws Exception {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        if (withHold) {
            holdExists(accountId, "chl-1");
        }
        doThrow(firstClosure(firstAborted, accountId)).when(settlementService)
                .registerCompleted(accountId, "chl-1", type, verdict, EVENT_ID);

        assertThatCode(() -> service.resolveAttempt(attempt(type, verdict, false, false, List.of())))
                .doesNotThrowAnyException();

        assertRejectionPublished(firstAborted ? "ATTEMPT_ALREADY_ABORTED" : "ATTEMPT_ALREADY_SETTLED");
        // The registry decides first: no hold is read, nothing is credited, released or consumed.
        verifyNoInteractions(coinsCreditService, lifeCreditService, lifeHoldTransactionService,
                inventoryItemService);
    }

    @ParameterizedTest(name = "first closure aborted: {0}, with hold: {1}")
    @MethodSource("secondAborts")
    void aSecondAbortIsRejectedByTheRegistryBeforeReadingTheHold(boolean firstAborted, boolean withHold)
            throws Exception {
        UUID accountId = lockAccountForAbort("evt-abort-9");
        if (withHold) {
            holdExists(accountId, "chl-1");
        }
        doThrow(firstClosure(firstAborted, accountId)).when(settlementService)
                .registerAborted(accountId, "chl-1", "evt-abort-9");

        assertThatCode(() -> service.resolveAbortedAttempt(
                new ChallengeAbortCommand("evt-abort-9", PRODUCER, "stu-1", "crs-1", "chl-1")))
                .doesNotThrowAnyException();

        assertRejectionPublished(firstAborted ? "ATTEMPT_ALREADY_ABORTED" : "ATTEMPT_ALREADY_SETTLED");
        verifyNoInteractions(lifeHoldTransactionService, inventoryItemService, coinsCreditService,
                lifeCreditService);
        // The rejection is registered with the eventType of the abort.
        verify(idempotencyPort, times(2)).registerIfAbsent(eq("evt-abort-9"), eq("CHALLENGE_ABORTED"), any());
    }

    @ParameterizedTest
    @EnumSource(ChallengeType.class)
    void everyCompletedClosureIsRegisteredRightAfterTheLockAndBeforeTheSettlement(ChallengeType type) {
        UUID accountId = lockAccountForAbort(EVENT_ID);

        service.resolveAttempt(attempt(type, AttemptStatus.APPROVED, false, false, List.of()));

        InOrder order = inOrder(accountAccessService, settlementService, lifeHoldTransactionService,
                lifeCreditService);
        order.verify(accountAccessService).lockByKey(new AccountKey("stu-1", "crs-1"));
        order.verify(settlementService).registerCompleted(accountId, "chl-1", type, AttemptStatus.APPROVED,
                EVENT_ID);
        // The first thing the settler does: the recovery credits, the others look for the hold.
        if (type == ChallengeType.LIVES) {
            order.verify(lifeCreditService).applyRecoveryCredit(EVENT_ID, accountId, "chl-1");
        } else {
            order.verify(lifeHoldTransactionService).findLifeHold(accountId, "chl-1");
        }
        verifyNoMoreInteractions(settlementService);
        assertApplied(EVENT_ID, "chl-1");
    }

    @Test
    void anAbortIsRegisteredRightAfterTheLockAndBeforeReadingTheHold() {
        UUID accountId = lockAccountForAbort("evt-abort-10");
        holdExists(accountId, "chl-1");

        service.resolveAbortedAttempt(new ChallengeAbortCommand("evt-abort-10", PRODUCER, "stu-1", "crs-1", "chl-1"));

        InOrder order = inOrder(accountAccessService, settlementService, lifeHoldTransactionService);
        order.verify(accountAccessService).lockByKey(new AccountKey("stu-1", "crs-1"));
        order.verify(settlementService).registerAborted(accountId, "chl-1", "evt-abort-10");
        order.verify(lifeHoldTransactionService).findLifeHold(accountId, "chl-1");
        order.verify(lifeHoldTransactionService).releaseForChallengeCancellation(accountId, "chl-1");
        verifyNoMoreInteractions(settlementService);
        assertApplied("evt-abort-10", "chl-1");
    }

    @Test
    void aClosureOfAnUnknownAccountNeverReachesTheRegistry() {
        when(idempotencyPort.registerIfAbsent(any(), any(), any())).thenReturn(1);
        when(accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1")))
                .thenThrow(new AccountNotFoundException("stu-1", "crs-1"));

        service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.APPROVED, false, false, List.of()));
        service.resolveAbortedAttempt(new ChallengeAbortCommand("evt-abort-11", PRODUCER, "stu-1", "crs-1", "chl-1"));

        verifyNoInteractions(settlementService);
    }

    @Test
    void aBusinessRejectionAfterTheRegistryRollsBackTheTransactionThatWroteTheClosure() throws Exception {
        UUID accountId = lockAccountForAbort(EVENT_ID);
        doThrow(new InvalidChallengeCreditAmountException("amount"))
                .when(coinsCreditService).applyChallengeCredit(any(), any(), any(), any());

        service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.APPROVED, false, false, List.of()));

        // The closure is registered in the transaction of the attempt, which rolls back; only the
        // rejection, in its own transaction, commits.
        InOrder order = inOrder(transactionManager, settlementService, outboxEventPort);
        order.verify(transactionManager).getTransaction(any());
        order.verify(settlementService).registerCompleted(accountId, "chl-1", ChallengeType.NORMAL,
                AttemptStatus.APPROVED, EVENT_ID);
        order.verify(transactionManager).rollback(any());
        order.verify(outboxEventPort).append(any());
        order.verify(transactionManager).commit(any());
        verify(transactionManager, times(1)).commit(any());
        assertRejectionPublished("INVALID_COINS_AWARDED");
    }

    @Test
    void theSettlementTransactionIsRequiredAndReadCommitted() {
        lockAccountForAbort(EVENT_ID);

        service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, false, false, List.of()));

        List<TransactionDefinition> opened = openedTransactions();
        assertThat(opened).hasSize(1);
        assertRequiredReadCommitted(opened.get(0));
    }

    @Test
    void theAbortTransactionIsRequiredAndReadCommitted() {
        lockAccountForAbort("evt-abort-11");

        service.resolveAbortedAttempt(new ChallengeAbortCommand("evt-abort-11", PRODUCER, "stu-1", "crs-1", "chl-1"));

        List<TransactionDefinition> opened = openedTransactions();
        assertThat(opened).hasSize(1);
        assertRequiredReadCommitted(opened.get(0));
    }

    @Test
    void theRejectionTransactionStaysRequiresNewWithTheDefaultIsolation() {
        lockAccountForAbort(EVENT_ID);
        doThrow(new InvalidChallengeCreditAmountException("amount"))
                .when(coinsCreditService).applyChallengeCredit(any(), any(), any(), any());

        service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.APPROVED, false, false, List.of()));

        List<TransactionDefinition> opened = openedTransactions();
        assertThat(opened).hasSize(2);
        assertRequiredReadCommitted(opened.get(0));
        assertThat(opened.get(1).getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        assertThat(opened.get(1).getIsolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_DEFAULT);
    }

    @Test
    void aClosureWithoutARegisteredClosureWhoseHoldWasReleasedByAnAbortIsStillRejectedAsInvalidState()
            throws Exception {
        // Backup defense: an attempt closed before challenge_settlements existed has no row (no backfill).
        for (LifeHoldReleaseReason reason : List.of(LifeHoldReleaseReason.CHALLENGE_ABORTED,
                LifeHoldReleaseReason.ACCOUNT_DEACTIVATED)) {
            reset(outboxEventPort, lifeHoldTransactionService, accountAccessService,
                    idempotencyPort);
            UUID accountId = lockAccountForAbort(EVENT_ID);
            LifeHoldEntity released = hold(accountId);
            released.release(reason, SYSTEM_USER);
            when(lifeHoldTransactionService.findLifeHold(accountId, "chl-1")).thenReturn(Optional.of(released));
            doThrow(new LifeHoldInvalidStateException(UUID.randomUUID(), LifeHoldStatus.RELEASED))
                    .when(lifeHoldTransactionService)
                    .resolveLifeHold(EVENT_ID, accountId, "chl-1", LifeResolution.CHALLENGE_FAILED);

            service.resolveAttempt(attempt(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, true, false, List.of()));

            assertRejectionPublished("LIFE_HOLD_INVALID_STATE");
        }
    }

    private static RuntimeException firstClosure(boolean aborted, UUID accountId) {
        return aborted ? new AttemptAlreadyAbortedException(accountId, "chl-1")
                : new AttemptAlreadySettledException(accountId, "chl-1");
    }

    private void holdExists(UUID accountId, String challengeId) {
        when(lifeHoldTransactionService.findLifeHold(accountId, challengeId))
                .thenReturn(Optional.of(hold(accountId)));
    }

    private List<TransactionDefinition> openedTransactions() {
        ArgumentCaptor<TransactionDefinition> definitions = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactionManager, org.mockito.Mockito.atLeastOnce()).getTransaction(definitions.capture());
        return definitions.getAllValues();
    }

    private static void assertRequiredReadCommitted(TransactionDefinition definition) {
        assertThat(definition.getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRED);
        assertThat(definition.getIsolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    private UUID lockAccountForAbort(String eventId) {
        UUID accountId = UUID.randomUUID();
        when(idempotencyPort.registerIfAbsent(eq(eventId), any(), any())).thenReturn(1);
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1"))).thenReturn(account);
        return accountId;
    }

    private static LifeHoldEntity hold(UUID accountId) {
        return LifeHoldEntity.open(UUID.randomUUID(), accountId, "stu-1", "crs-1", "chl-1", "00000000-0000-0000-0000-000000000000");
    }

    private void assertRejectionPublished(String expectedReason) throws Exception {
        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxEventPort).append(captor.capture());
        OutboxMessage message = captor.getValue();
        assertThat(message.getEventType()).isEqualTo("LIQUIDATION_REJECTED");
        JsonNode payload = objectMapper.readTree(message.getPayload());
        assertThat(payload.get("reason").asText()).isEqualTo(expectedReason);
    }

    /** One LIQUIDATION_APPLIED, the only thing written to the outbox, correlated to the Motor event. */
    private void assertApplied(String eventId, String challengeId) {
        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxEventPort).append(captor.capture());
        OutboxMessage message = captor.getValue();
        assertThat(message.getEventType()).isEqualTo("LIQUIDATION_APPLIED");
        assertThat(message.getEventId()).isNotEqualTo(eventId);
        assertThat(message.getAggregateType()).isEqualTo("CHALLENGE");
        assertThat(message.getAggregateId()).isEqualTo(challengeId);
        assertThat(message.getPartitionKey()).isEqualTo("stu-1:crs-1");
        try {
            JsonNode payload = objectMapper.readTree(message.getPayload());
            assertThat(payload.get("correlation_id").asText()).isEqualTo(eventId);
            assertThat(payload.get("student_id").asText()).isEqualTo("stu-1");
            assertThat(payload.get("course_id").asText()).isEqualTo("crs-1");
            assertThat(payload.get("attempt_id").asText()).isEqualTo(challengeId);
            assertThat(payload.get("life_delta").isNull()).isTrue();
            assertThat(payload.get("net_life_delta").isNull()).isTrue();
            assertThat(payload.get("outcome_version").isNull()).isTrue();
            assertThat(payload.size()).isEqualTo(10);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- reversal of a settled attempt

    private static final UUID PROFESSOR = UUID.fromString("5d2d7f3a-1f0e-4b53-9d0b-2f6a1d8b7c11");

    private static ChallengeReversalCommand reversal() {
        return new ChallengeReversalCommand(attempt(ChallengeType.NORMAL, AttemptStatus.APPROVED, false, false,
                List.of()), "Intento invalidado", PROFESSOR, ActorRole.PROFESSOR);
    }

    private UUID theAccountIsLocked() {
        UUID accountId = UUID.randomUUID();
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1"))).thenReturn(account);
        return accountId;
    }

    private OutboxMessage publishedOnce() {
        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxEventPort).append(captor.capture());
        return captor.getValue();
    }

    @Test
    void aReversalLocksTheAccountReversesAndAnswersLiquidationReversed() throws Exception {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER)).thenReturn(1);
        when(reverser.reverse(any(), eq(accountId))).thenReturn(new ReversalOutcome(true, false, 1, new ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot(ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus.REVERSED, ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType.COMPLETED, false, 2, 0, "e", "e", 0, ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason.REVERSED_NO_LIFE_CHANGE, 0, 0, ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason.REVERSED_NO_LIFE_CHANGE)));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.reverseSettledAttempt(reversal());

            assertThat(audit.lines("LIQUIDATION_REVERSED")).singleElement().satisfies(line -> {
                Map<String, String> fields = AuditLogCapture.fields(line);
                assertThat(fields.get("coinsReversed")).isEqualTo("true");
                assertThat(fields.get("lifeReversed")).isEqualTo("false");
                assertThat(fields.get("chargesRestored")).isEqualTo("1");
            });
        }

        OutboxMessage message = publishedOnce();
        assertThat(message.getEventType()).isEqualTo("LIQUIDATION_REVERSED");
        assertThat(message.getEventId()).isNotEqualTo(EVENT_ID);
        assertThat(message.getPartitionKey()).isEqualTo("stu-1:crs-1");
        JsonNode payload = objectMapper.readTree(message.getPayload());
        assertThat(payload.get("correlation_id").asText()).isEqualTo(EVENT_ID);
        assertThat(payload.get("attempt_id").asText()).isEqualTo("chl-1");
        assertThat(payload.has("reason")).isFalse();
        verifyNoInteractions(settlementService);
    }

    @Test
    void aRedeliveredReversalChangesNothingAndAnswersNothing() {
        when(idempotencyPort.registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER)).thenReturn(0);

        service.reverseSettledAttempt(reversal());

        verifyNoInteractions(accountAccessService, reverser, outboxEventPort);
    }

    @Test
    void aBusinessRejectionRollsBackAndAnswersLiquidationReversalRejectedInAnotherTransaction() throws Exception {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER)).thenReturn(1);
        when(reverser.reverse(any(), eq(accountId))).thenThrow(new ReversalBlockedByPendingHoldsException(accountId,
                BigDecimal.ZERO, BigDecimal.TEN));

        service.reverseSettledAttempt(reversal());

        // Once at the start of the attempt (rolled back) and once to publish the rejection.
        verify(idempotencyPort, times(2)).registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER);
        OutboxMessage message = publishedOnce();
        assertThat(message.getEventType()).isEqualTo("LIQUIDATION_REVERSAL_REJECTED");
        JsonNode payload = objectMapper.readTree(message.getPayload());
        assertThat(payload.get("reason").asText()).isEqualTo("REVERSAL_BLOCKED_BY_PENDING_HOLDS");
        assertThat(payload.get("correlation_id").asText()).isEqualTo(EVENT_ID);
        assertThat(meters.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "reversal_rejected")
                .tag("reason", "reversal_blocked_by_pending_holds").counter().count()).isEqualTo(1.0);
    }

    @Test
    void aRejectedReversalWhoseEventWasAlreadyAnsweredIsNotPublishedAgain() {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER)).thenReturn(1, 0);
        when(reverser.reverse(any(), eq(accountId))).thenThrow(new ReversalBlockedByPendingHoldsException(accountId,
                BigDecimal.ZERO, BigDecimal.TEN));

        service.reverseSettledAttempt(reversal());

        verify(idempotencyPort, times(2)).registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER);
        verifyNoInteractions(outboxEventPort);
    }

    @Test
    void anInactiveAccountIsRejectedAsInactive() throws Exception {
        UUID accountId = UUID.randomUUID();
        StudentAccount account = mock(StudentAccount.class);
        org.mockito.Mockito.doThrow(new AccountInactiveException(accountId)).when(account).requireActive();
        when(accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1"))).thenReturn(account);
        when(idempotencyPort.registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER)).thenReturn(1);

        service.reverseSettledAttempt(reversal());

        assertThat(objectMapper.readTree(publishedOnce().getPayload()).get("reason").asText())
                .isEqualTo("ACCOUNT_INACTIVE");
        verifyNoInteractions(reverser);
    }

    @Test
    void aTechnicalFailureIsNotCaughtSoTheRetriesAndTheDlqAct() {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER)).thenReturn(1);
        when(reverser.reverse(any(), eq(accountId))).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> service.reverseSettledAttempt(reversal())).isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(outboxEventPort);
    }

    @Test
    void aReversalRefusedBeforeTheDatabaseOnlyRegistersTheEventAndAnswers() throws Exception {
        when(idempotencyPort.registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER)).thenReturn(1);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.rejectReversal(new ChallengeReversalRejectionCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1",
                    "chl-1", "REVERSAL_DATA_MISMATCH", List.of("challenge_type")));

            assertThat(audit.lines("LIQUIDATION_REVERSAL_REJECTED")).singleElement().satisfies(line ->
                    assertThat(AuditLogCapture.fields(line).get("invalidFields")).isEqualTo("challenge_type"));
        }

        JsonNode payload = objectMapper.readTree(publishedOnce().getPayload());
        assertThat(payload.get("reason").asText()).isEqualTo("REVERSAL_DATA_MISMATCH");
        assertThat(payload.has("invalid_fields")).isFalse();
        verifyNoInteractions(accountAccessService, reverser);
    }

    @Test
    void aRedeliveredRefusedReversalAnswersOnlyOnce() {
        when(idempotencyPort.registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER)).thenReturn(0);

        service.rejectReversal(new ChallengeReversalRejectionCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1", "chl-1",
                "REASON_REQUIRED", List.of()));

        verifyNoInteractions(outboxEventPort);
    }

    @Test
    void theReversalTransactionIsRequiredAndReadCommitted() {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER)).thenReturn(1);
        when(reverser.reverse(any(), eq(accountId))).thenReturn(new ReversalOutcome(true, false, 0, new ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot(ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus.REVERSED, ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType.COMPLETED, false, 2, 0, "e", "e", 0, ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason.REVERSED_NO_LIFE_CHANGE, 0, 0, ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason.REVERSED_NO_LIFE_CHANGE)));

        service.reverseSettledAttempt(reversal());

        List<TransactionDefinition> opened = openedTransactions();
        assertThat(opened).hasSize(1);
        assertRequiredReadCommitted(opened.get(0));
    }

    @Test
    void theReversalRejectionTransactionStaysRequiresNewWithTheDefaultIsolation() {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER)).thenReturn(1);
        when(reverser.reverse(any(), eq(accountId))).thenThrow(new NothingToReverseException(accountId, "chl-1"));

        service.reverseSettledAttempt(reversal());

        List<TransactionDefinition> opened = openedTransactions();
        assertThat(opened).hasSize(2);
        assertRequiredReadCommitted(opened.get(0));
        assertThat(opened.get(1).getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        assertThat(opened.get(1).getIsolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_DEFAULT);
    }

    @Test
    void aReversalRefusedBeforeTheDatabaseOpensOnlyTheRequiresNewTransaction() {
        when(idempotencyPort.registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER)).thenReturn(1);

        service.rejectReversal(new ChallengeReversalRejectionCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1", "chl-1",
                "REASON_REQUIRED", List.of()));

        List<TransactionDefinition> opened = openedTransactions();
        assertThat(opened).hasSize(1);
        assertThat(opened.get(0).getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        assertThat(opened.get(0).getIsolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_DEFAULT);
    }

    @Test
    void aDataMismatchLeavesTheNameOfTheCheckThatFailedInTheAuditLine() throws Exception {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, "CHALLENGE_REVERSED", PRODUCER)).thenReturn(1);
        when(reverser.reverse(any(), eq(accountId)))
                .thenThrow(new ReversalDataMismatchException(accountId, "chl-1", "resources.coins"));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.reverseSettledAttempt(reversal());

            assertThat(audit.lines("LIQUIDATION_REVERSAL_REJECTED")).singleElement().satisfies(line ->
                    assertThat(AuditLogCapture.fields(line).get("invalidFields")).isEqualTo("resources.coins"));
        }
        JsonNode payload = objectMapper.readTree(publishedOnce().getPayload());
        assertThat(payload.get("reason").asText()).isEqualTo("REVERSAL_DATA_MISMATCH");
        assertThat(payload.has("invalid_fields")).isFalse();
    }
}
