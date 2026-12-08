package ar.edu.utn.frc.tup.p4.listeners.challenges;

import ar.edu.utn.frc.tup.p4.services.lives.LifeReversalService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryChargeRestoreService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalCommand;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAbortCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryLateClosureService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryShieldAdjustmentService;
import ar.edu.utn.frc.tup.p4.services.lives.LifeAdjustmentService;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeResolutionService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeResultRevisionRepository;
import ar.edu.utn.frc.tup.p4.services.coins.ChallengeAdjustmentService;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeAttemptReverser;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeLifeShieldAdjuster;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeResultRectifier;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeAttemptSettler;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeAbortFlow;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeClosureTransactions;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeLiquidationFlow;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeRectificationFlow;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeReversalFlow;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeFlagAuditor;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeLiquidationMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeLiquidationReporter;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeResolutionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.lives.LifeCreditService;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEnvelopeReader;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * How the challenge flow is plugged into the application. If the handler is not registered, Motor publishes
 * and nobody listens, and nothing fails at startup. The MySQL end-to-end suite already runs with the flag on,
 * so what is checked here is what it cannot notice: that the flag really switches the flow on and off, that
 * the shared dispatcher routes both event types to the handler, and that the flag stays on by default.
 */
class ChallengeResolverWiringTest {

    private static final String FLAG = "app.challenges.resolver.enabled";
    private static final String TOPIC = "challenges.events";

    private final ChallengeResolutionService resolution = mock(ChallengeResolutionService.class);

    private final ApplicationContextRunner handlerRunner = new ApplicationContextRunner()
            .withUserConfiguration(ChallengeEventsInboundHandler.class, InboundEventDispatcher.class,
                    InboundEnvelopeReader.class)
            .withBean(ObjectMapper.class, () -> new MappersConfig().objectMapper())
            .withBean(ChallengeResolutionService.class, () -> resolution)
            .withBean(LifeParametersProvider.class, () -> mock(LifeParametersProvider.class));

    private final ApplicationContextRunner orchestratorRunner = new ApplicationContextRunner()
            .withUserConfiguration(ChallengeResolutionServiceImpl.class, ChallengeLiquidationFlow.class,
                    ChallengeAbortFlow.class, ChallengeReversalFlow.class, ChallengeRectificationFlow.class,
                    ChallengeClosureTransactions.class, ChallengeLiquidationReporter.class,
                    ChallengeLiquidationMetrics.class, ChallengeFlagAuditor.class,
                    ChallengeAttemptSettler.class, ChallengeAttemptReverser.class, ChallengeResultRectifier.class,
                    ChallengeLifeShieldAdjuster.class)
            .withBean(ObjectMapper.class, () -> new MappersConfig().objectMapper())
            .withBean(ProcessedEventRepository.class, () -> mock(ProcessedEventRepository.class))
            .withBean(AccountAccessService.class, () -> mock(AccountAccessService.class))
            .withBean(ChallengeSettlementService.class, () -> mock(ChallengeSettlementService.class))
            .withBean(CoinsCreditService.class, () -> mock(CoinsCreditService.class))
            .withBean(LifeHoldTransactionService.class, () -> mock(LifeHoldTransactionService.class))
            .withBean(InventoryItemService.class, () -> mock(InventoryItemService.class))
            .withBean(LifeCreditService.class, () -> mock(LifeCreditService.class))
            .withBean(LedgerReversalService.class, () -> mock(LedgerReversalService.class))
            .withBean(LifeReversalService.class, () -> mock(LifeReversalService.class))
            .withBean(LifeAdjustmentService.class, () -> mock(LifeAdjustmentService.class))
            .withBean(InventoryShieldAdjustmentService.class, () -> mock(InventoryShieldAdjustmentService.class))
            .withBean(InventoryLateClosureService.class, () -> mock(InventoryLateClosureService.class))
            .withBean(InventoryChargeRestoreService.class, () -> mock(InventoryChargeRestoreService.class))
            .withBean(LifeParametersProvider.class, () -> mock(LifeParametersProvider.class))
            .withBean(OutboxEventPort.class, () -> mock(OutboxEventPort.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
            .withBean(AuditLogger.class, AuditLogger::new)
            .withBean(ChallengeAdjustmentService.class, () -> mock(ChallengeAdjustmentService.class))
            .withBean(ChallengeLifeOutcomeService.class, () -> mock(ChallengeLifeOutcomeService.class))
            .withBean(ChallengeResultRevisionRepository.class, () -> mock(ChallengeResultRevisionRepository.class))
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withBean(LifeHoldRepository.class, () -> mock(LifeHoldRepository.class));

    @Test
    void withTheFlagOnTheHandlerListensToTheFourEventTypesOfChallengesEvents() {
        handlerRunner.withPropertyValues(FLAG + "=true").run(context -> {
            assertThat(context).hasSingleBean(ChallengeEventsInboundHandler.class);
            ChallengeEventsInboundHandler handler = context.getBean(ChallengeEventsInboundHandler.class);
            assertThat(handler.topic()).isEqualTo(TOPIC);
            assertThat(handler.eventTypes())
                    .isEqualTo(Set.of("CHALLENGE_COMPLETED", "CHALLENGE_ABORTED", "CHALLENGE_REVERSED",
                            "CHALLENGE_RESULT_RECTIFIED"));
            assertThat(context.getBean(InboundEventDispatcher.class).subscribedTopics()).containsExactly(TOPIC);
        });
    }

    @Test
    void withTheFlagOffNobodyListensToChallengesEvents() {
        handlerRunner.withPropertyValues(FLAG + "=false").run(context -> {
            assertThat(context).doesNotHaveBean(ChallengeEventsInboundHandler.class);
            assertThat(context.getBean(InboundEventDispatcher.class).subscribedTopics()).isEmpty();
        });
    }

    @Test
    void withoutTheFlagTheHandlerIsOffToo() {
        handlerRunner.run(context -> assertThat(context).doesNotHaveBean(ChallengeEventsInboundHandler.class));
    }

    @Test
    void theDispatcherRoutesACompletedEventToTheSettlement() {
        handlerRunner.withPropertyValues(FLAG + "=true").run(context -> {
            context.getBean(InboundEventDispatcher.class).dispatch(TOPIC, "key",
                    envelope("CHALLENGE_COMPLETED", """
                            {"id_user": "stu-1", "id_course": "crs-1", "id_attempt": "att-1",
                             "challenge_type": "NORMAL", "resources": {"coins": 10},
                             "result": {"status": "APPROVED"}}"""));

            verify(resolution).resolveAttempt(any(ChallengeAttemptCommand.class));
            verifyNoMoreInteractions(resolution);
        });
    }

    @Test
    void theDispatcherRoutesAnAbortedEventToTheRelease() {
        handlerRunner.withPropertyValues(FLAG + "=true").run(context -> {
            context.getBean(InboundEventDispatcher.class).dispatch(TOPIC, "key",
                    envelope("CHALLENGE_ABORTED", """
                            {"id_user": "stu-1", "id_course": "crs-1", "id_attempt": "att-1",
                             "challenge_type": "NORMAL", "result": {"status": "DISAPPROVE"}}"""));

            verify(resolution).resolveAbortedAttempt(any(ChallengeAbortCommand.class));
            verifyNoMoreInteractions(resolution);
        });
    }

    @Test
    void theDispatcherRoutesAReversedEventToTheReversal() {
        handlerRunner.withPropertyValues(FLAG + "=true").run(context -> {
            context.getBean(InboundEventDispatcher.class).dispatch(TOPIC, "key",
                    envelope("CHALLENGE_REVERSED", """
                            {"id_user": "stu-1", "id_course": "crs-1", "id_attempt": "att-1",
                             "challenge_type": "NORMAL", "resources": {"coins": 10},
                             "result": {"status": "APPROVED"}, "reason": "Intento invalidado",
                             "requested_by": "5d2d7f3a-1f0e-4b53-9d0b-2f6a1d8b7c11",
                             "requested_by_role": "PROFESSOR"}"""));

            verify(resolution).reverseSettledAttempt(any(ChallengeReversalCommand.class));
            verifyNoMoreInteractions(resolution);
        });
    }

    @Test
    void theOrchestratorExistsOnlyWithTheFlagOn() {
        orchestratorRunner.withPropertyValues(FLAG + "=true")
                .run(context -> assertThat(context).hasSingleBean(ChallengeResolutionService.class));
        orchestratorRunner.withPropertyValues(FLAG + "=false")
                .run(context -> assertThat(context).doesNotHaveBean(ChallengeResolutionService.class));
        orchestratorRunner.run(context -> assertThat(context).doesNotHaveBean(ChallengeResolutionService.class));
    }

    /** The test properties shadow the main ones, so the real default has to be read from the main file. */
    @Test
    void theFlagIsOnByDefaultInTheApplicationProperties() throws IOException {
        Properties main = new Properties();
        try (InputStream in = Files.newInputStream(Path.of("src/main/resources/application.properties"))) {
            main.load(in);
        }

        assertThat(main.getProperty(FLAG))
                .as("with the flag off, Motor's results are published and nobody settles them")
                .isEqualTo("true");
    }

    private static String envelope(String eventType, String payload) {
        return """
                {"organization_id": "%s", "event_id": "%s", "event_type": "%s", "event_version": 1, "timestamp": "2026-10-02T12:00:00Z",
                 "producer": "motor-test", "payload": %s}
                """.formatted(TestOrganizations.TEST_ORGANIZATION_ID, UUID.randomUUID(), eventType, payload);
    }
}
