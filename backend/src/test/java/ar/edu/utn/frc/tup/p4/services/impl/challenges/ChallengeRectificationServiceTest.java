package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationRejectionCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeTechnicalFailureCommand;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptNotSettledException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.AdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The orchestration of CHALLENGE_RESULT_RECTIFIED: idempotency, the lock of the account, the
 * transactions and the answer to Motor. What the rectifier decides has its own tests.
 */
class ChallengeRectificationServiceTest {
private final ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService lifeOutcomeService = org.mockito.Mockito.mock(
            ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService.class,
            inv -> inv.getMethod().getReturnType() == ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot.class
                    ? ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot.notSettled() : null);


    private static final String EVENT_ID = "evt-1";
    private static final String PRODUCER = "tema-03-challenges-service";
    private static final String TYPE = "CHALLENGE_RESULT_RECTIFIED";

    private final ProcessedEventRepository idempotencyPort = mock(ProcessedEventRepository.class);
    private final AccountAccessService accountAccessService = mock(AccountAccessService.class);
    private final OutboxEventPort outboxEventPort = mock(OutboxEventPort.class);
    private final ChallengeResultRectifier rectifier = mock(ChallengeResultRectifier.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ObjectMapper objectMapper = new MappersConfig().objectMapper();
    private final AuditLogger auditLogger = new AuditLogger();

    private ChallengeResolutionServiceImpl service;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        ChallengeClosureTransactions transactions = new ChallengeClosureTransactions(idempotencyPort,
                accountAccessService, transactionManager);
        ChallengeSettlementService settlementService = mock(ChallengeSettlementService.class);
        LifeHoldTransactionService lifeHoldTransactionService = mock(LifeHoldTransactionService.class);
        InventoryItemService inventoryItemService = mock(InventoryItemService.class);
        ChallengeLiquidationReporter reporter = new ChallengeLiquidationReporter(outboxEventPort, objectMapper,
                auditLogger, new ChallengeLiquidationMetrics(meters));
        service = new ChallengeResolutionServiceImpl(
                new ChallengeLiquidationFlow(transactions, settlementService, mock(ChallengeAttemptSettler.class),
                        reporter, lifeOutcomeService),
                new ChallengeAbortFlow(transactions, settlementService, lifeHoldTransactionService,
                        inventoryItemService, reporter, lifeOutcomeService),
                new ChallengeReversalFlow(transactions, mock(ChallengeAttemptReverser.class), reporter),
                new ChallengeRectificationFlow(transactions, rectifier, reporter));
    }

    private static ChallengeRectificationCommand rectification() {
        return new ChallengeRectificationCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1", "att-1", 2,
                new BigDecimal("30.00"), AttemptStatus.APPROVED);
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

    private List<TransactionDefinition> openedTransactions() {
        ArgumentCaptor<TransactionDefinition> captor = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactionManager, org.mockito.Mockito.atLeast(0)).getTransaction(captor.capture());
        return captor.getAllValues();
    }

    @Test
    @DisplayName("Una rectificación bloquea la cuenta, la aplica y responde LIQUIDATION_ADJUSTED")
    void aRectificationLocksTheAccountAppliesAndAnswersAdjusted() throws Exception {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, TYPE, PRODUCER)).thenReturn(1);
        when(rectifier.rectify(any(), eq(accountId)))
                .thenReturn(new AdjustmentOutcome(new BigDecimal("10.00"), new BigDecimal("30.00"), 0, 0, new ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot(ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus.SETTLED, ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType.COMPLETED, false, 1, 0, "e", "e", 0, ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE, 0, 0, ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE)));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.rectifyResult(rectification());

            assertThat(audit.lines("CHALLENGE_RESULT_ADJUSTED")).singleElement().satisfies(line -> {
                var fields = AuditLogCapture.fields(line);
                assertThat(fields.get("resultRevision")).isEqualTo("2");
                assertThat(fields.get("coinsDelta")).isEqualTo("10.00");
                assertThat(fields.get("coinsTotal")).isEqualTo("30.00");
            });
        }

        OutboxMessage message = publishedOnce();
        assertThat(message.getEventType()).isEqualTo("LIQUIDATION_ADJUSTED");
        assertThat(message.getEventId()).isNotEqualTo(EVENT_ID);
        assertThat(message.getAggregateType()).isEqualTo("CHALLENGE");
        assertThat(message.getPartitionKey()).isEqualTo("stu-1:crs-1");
        JsonNode payload = objectMapper.readTree(message.getPayload());
        assertThat(payload.get("correlation_id").asText()).isEqualTo(EVENT_ID);
        assertThat(payload.get("student_id").asText()).isEqualTo("stu-1");
        assertThat(payload.get("course_id").asText()).isEqualTo("crs-1");
        assertThat(payload.get("attempt_id").asText()).isEqualTo("att-1");
        assertThat(payload.get("result_revision").asInt()).isEqualTo(2);
        assertThat(payload.get("coins_delta").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(payload.get("coins_total").decimalValue()).isEqualByComparingTo("30.00");
        assertThat(meters.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "adjusted")
                .tag("reason", "none").counter().count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("Un ajuste sin movimiento también responde LIQUIDATION_ADJUSTED, con coins_delta 0")
    void anAdjustmentWithoutMovementStillAnswersAdjusted() throws Exception {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, TYPE, PRODUCER)).thenReturn(1);
        when(rectifier.rectify(any(), eq(accountId)))
                .thenReturn(new AdjustmentOutcome(BigDecimal.ZERO, new BigDecimal("30.00"), 0, 0, new ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot(ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus.SETTLED, ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType.COMPLETED, false, 1, 0, "e", "e", 0, ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE, 0, 0, ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE)));

        service.rectifyResult(rectification());

        JsonNode payload = objectMapper.readTree(publishedOnce().getPayload());
        assertThat(payload.get("coins_delta").decimalValue()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("Un reenvío con el mismo event_id no cambia nada ni responde")
    void aRedeliveredRectificationChangesNothingAndAnswersNothing() {
        when(idempotencyPort.registerIfAbsent(EVENT_ID, TYPE, PRODUCER)).thenReturn(0);

        service.rectifyResult(rectification());

        verifyNoInteractions(accountAccessService, rectifier, outboxEventPort);
    }

    @Test
    @DisplayName("Un motivo de negocio revierte el intento y responde el rechazo en otra transacción")
    void aBusinessRejectionRollsBackAndAnswersTheRejectionInAnotherTransaction() throws Exception {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, TYPE, PRODUCER)).thenReturn(1);
        when(rectifier.rectify(any(), eq(accountId))).thenThrow(new AdjustmentBlockedByPendingHoldsException(
                accountId, BigDecimal.ZERO, BigDecimal.TEN));

        service.rectifyResult(rectification());

        // Once at the start of the attempt (rolled back) and once to publish the rejection.
        verify(idempotencyPort, times(2)).registerIfAbsent(EVENT_ID, TYPE, PRODUCER);
        OutboxMessage message = publishedOnce();
        assertThat(message.getEventType()).isEqualTo("LIQUIDATION_ADJUSTMENT_REJECTED");
        JsonNode payload = objectMapper.readTree(message.getPayload());
        assertThat(payload.get("reason").asText()).isEqualTo("ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS");
        assertThat(payload.get("correlation_id").asText()).isEqualTo(EVENT_ID);
        assertThat(payload.get("result_revision").asInt()).isEqualTo(2);
        assertThat(payload.has("invalid_fields")).isFalse();
        assertThat(meters.get(ChallengeLiquidationMetrics.LIQUIDATION).tag("result", "adjustment_rejected")
                .tag("reason", "adjustment_blocked_by_pending_holds").counter().count()).isEqualTo(1.0);
        List<TransactionDefinition> opened = openedTransactions();
        assertThat(opened).hasSize(2);
        assertThat(opened.get(0).getIsolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThat(opened.get(1).getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Test
    @DisplayName("Un intento sin cierre liquidado se rechaza con ATTEMPT_NOT_SETTLED")
    void anAttemptNotSettledIsRejected() throws Exception {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, TYPE, PRODUCER)).thenReturn(1);
        when(rectifier.rectify(any(), eq(accountId))).thenThrow(new AttemptNotSettledException(accountId, "att-1"));

        service.rectifyResult(rectification());

        assertThat(objectMapper.readTree(publishedOnce().getPayload()).get("reason").asText())
                .isEqualTo("ATTEMPT_NOT_SETTLED");
    }

    @Test
    @DisplayName("Una cuenta inexistente se rechaza con ACCOUNT_NOT_FOUND")
    void aMissingAccountIsRejected() throws Exception {
        when(idempotencyPort.registerIfAbsent(EVENT_ID, TYPE, PRODUCER)).thenReturn(1);
        when(accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1")))
                .thenThrow(new AccountNotFoundException("stu-1", "crs-1"));

        service.rectifyResult(rectification());

        assertThat(objectMapper.readTree(publishedOnce().getPayload()).get("reason").asText())
                .isEqualTo("ACCOUNT_NOT_FOUND");
        verifyNoInteractions(rectifier);
    }

    @Test
    @DisplayName("Una cuenta inactiva se rechaza con ACCOUNT_INACTIVE")
    void anInactiveAccountIsRejected() throws Exception {
        UUID accountId = UUID.randomUUID();
        StudentAccount account = mock(StudentAccount.class);
        doThrow(new AccountInactiveException(accountId)).when(account).requireActive();
        when(accountAccessService.lockByKey(new AccountKey("stu-1", "crs-1"))).thenReturn(account);
        when(idempotencyPort.registerIfAbsent(EVENT_ID, TYPE, PRODUCER)).thenReturn(1);

        service.rectifyResult(rectification());

        assertThat(objectMapper.readTree(publishedOnce().getPayload()).get("reason").asText())
                .isEqualTo("ACCOUNT_INACTIVE");
        verifyNoInteractions(rectifier);
    }

    @Test
    @DisplayName("Un fallo técnico no se atrapa: reintentos y DLT, sin responder nada")
    void aTechnicalFailureIsNotCaught() {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, TYPE, PRODUCER)).thenReturn(1);
        when(rectifier.rectify(any(), eq(accountId))).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> service.rectifyResult(rectification())).isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(outboxEventPort);
    }

    @Test
    @DisplayName("Un total o una revisión inválidos responden INVALID_PAYLOAD con los campos, sin tocar la base")
    void aRectificationRefusedBeforeTheDatabaseAnswersInvalidPayload() throws Exception {
        when(idempotencyPort.registerIfAbsent(EVENT_ID, TYPE, PRODUCER)).thenReturn(1);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.rejectRectification(new ChallengeRectificationRejectionCommand(EVENT_ID, PRODUCER, "stu-1",
                    "crs-1", "att-1", null, List.of("result_revision", "status", "target_coins")));

            assertThat(audit.lines("LIQUIDATION_ADJUSTMENT_REJECTED")).singleElement().satisfies(line ->
                    assertThat(AuditLogCapture.fields(line).get("invalidFields"))
                            .isEqualTo("result_revision,status,target_coins"));
        }

        JsonNode payload = objectMapper.readTree(publishedOnce().getPayload());
        assertThat(payload.get("reason").asText()).isEqualTo("INVALID_PAYLOAD");
        assertThat(payload.get("invalid_fields").toString()).isEqualTo("[\"result_revision\",\"status\",\"target_coins\"]");
        assertThat(payload.has("result_revision")).isFalse();
        verifyNoInteractions(accountAccessService, rectifier);
        List<TransactionDefinition> opened = openedTransactions();
        assertThat(opened).hasSize(1);
        assertThat(opened.get(0).getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Test
    @DisplayName("Una rectificación que agotó los reintentos responde TECHNICAL_FAILURE sin registrar el event_id")
    void aRectificationThatRanOutOfRetriesAnswersATechnicalFailureWithoutRegisteringItsEventId() throws Exception {
        service.rejectRectificationTechnicalFailure(new ChallengeTechnicalFailureCommand(EVENT_ID, PRODUCER,
                "stu-1", "crs-1", "att-1", 4));

        JsonNode payload = objectMapper.readTree(publishedOnce().getPayload());
        assertThat(payload.get("correlation_id").asText()).isEqualTo(EVENT_ID);
        assertThat(payload.get("reason").asText()).isEqualTo("TECHNICAL_FAILURE");
        assertThat(payload.get("result_revision").asInt()).isEqualTo(4);
        assertThat(payload.has("invalid_fields")).isFalse();
        verifyNoInteractions(idempotencyPort, accountAccessService, rectifier);
        List<TransactionDefinition> opened = openedTransactions();
        assertThat(opened).hasSize(1);
        assertThat(opened.get(0).getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Test
    @DisplayName("Un rechazo de negocio cuyo event_id ya se respondió no se publica de nuevo")
    void aRejectedRectificationWhoseEventWasAlreadyAnsweredIsNotPublishedAgain() {
        UUID accountId = theAccountIsLocked();
        when(idempotencyPort.registerIfAbsent(EVENT_ID, TYPE, PRODUCER)).thenReturn(1, 0);
        when(rectifier.rectify(any(), eq(accountId))).thenThrow(new AdjustmentBlockedByPendingHoldsException(
                accountId, BigDecimal.ZERO, BigDecimal.TEN));

        service.rectifyResult(rectification());

        verify(idempotencyPort, times(2)).registerIfAbsent(EVENT_ID, TYPE, PRODUCER);
        verifyNoInteractions(outboxEventPort);
    }

    @Test
    @DisplayName("Un rechazo reenviado con el mismo event_id responde una sola vez")
    void aRedeliveredRefusedRectificationAnswersOnlyOnce() {
        when(idempotencyPort.registerIfAbsent(EVENT_ID, TYPE, PRODUCER)).thenReturn(0);

        service.rejectRectification(new ChallengeRectificationRejectionCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1",
                "att-1", 1, List.of("target_coins")));

        verifyNoInteractions(outboxEventPort);
    }
}
