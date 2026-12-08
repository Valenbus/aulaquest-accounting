package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.MessagingSchedulingConfig;
import ar.edu.utn.frc.tup.p4.listeners.messaging.InboundEventsListener;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelayTrigger;
import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Two startup switches of the messaging (docs/test-plans/10 MSG-17 and 11 JOB-01): the common listener refuses to
 * start without an active handler, and {@code accounting.messaging.scheduling-enabled=false} leaves no scheduling
 * in the context, which is what turns off the relay and every other job.
 */
class MessagingStartupSwitchesTest {

    private final ApplicationContextRunner scheduling = new ApplicationContextRunner()
            .withUserConfiguration(MessagingSchedulingConfig.class);

    /** El disparador del relay al confirmar una transaccion (tpi-market#358), con un relay de mentira. */
    private final ApplicationContextRunner relayOnCommit = new ApplicationContextRunner()
            .withBean(OutboxRelay.class, () -> mock(OutboxRelay.class))
            .withBean(TracePropagation.class, () -> new TracePropagation(Tracer.NOOP, Propagator.NOOP))
            .withUserConfiguration(OutboxRelayTrigger.class);

    // MSG-17
    @Test
    void theCommonListenerDoesNotStartWithoutAnActiveHandler() {
        InboundEventDispatcher dispatcher = mock(InboundEventDispatcher.class);
        when(dispatcher.sharedTopics()).thenReturn(new String[0]);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> new InboundEventsListener(dispatcher, mock(MessagingMetrics.class)));

        assertTrue(failure.getMessage().contains("consumers-enabled"), failure.getMessage());
    }

    @Test
    void theCommonListenerStartsWithAnActiveHandler() {
        InboundEventDispatcher dispatcher = mock(InboundEventDispatcher.class);
        when(dispatcher.sharedTopics()).thenReturn(new String[] {"market.events"});

        assertDoesNotThrow(() -> new InboundEventsListener(dispatcher, mock(MessagingMetrics.class)));
    }

    // JOB-01
    @Test
    void withTheSchedulingOffNoScheduledMethodRuns() {
        scheduling.withPropertyValues("accounting.messaging.scheduling-enabled=false").run(context ->
                assertThat(context).doesNotHaveBean(ScheduledAnnotationBeanPostProcessor.class));
    }

    @Test
    void theSchedulingIsOnWhenTheFlagIsOnOrMissing() {
        scheduling.run(context -> assertThat(context).hasSingleBean(ScheduledAnnotationBeanPostProcessor.class));
        scheduling.withPropertyValues("accounting.messaging.scheduling-enabled=true").run(context ->
                assertThat(context).hasSingleBean(ScheduledAnnotationBeanPostProcessor.class));
    }

    @Test
    void theRelayWakesOnCommitWhenBothFlagsAreOnOrMissing() {
        relayOnCommit.run(context -> assertThat(context).hasSingleBean(OutboxRelayTrigger.class));
        relayOnCommit.withPropertyValues("accounting.messaging.scheduling-enabled=true",
                "accounting.messaging.relay-on-commit-enabled=true").run(context ->
                assertThat(context).hasSingleBean(OutboxRelayTrigger.class));
    }

    @Test
    void theRelayDoesNotWakeOnCommitWithItsFlagOff() {
        relayOnCommit.withPropertyValues("accounting.messaging.relay-on-commit-enabled=false").run(context ->
                assertThat(context).doesNotHaveBean(OutboxRelayTrigger.class));
    }

    @Test
    void theRelayDoesNotWakeOnCommitWithTheSchedulingOff() {
        // Los tests disparan el relay a mano: uno en segundo plano competiria con ellos.
        relayOnCommit.withPropertyValues("accounting.messaging.scheduling-enabled=false").run(context ->
                assertThat(context).doesNotHaveBean(OutboxRelayTrigger.class));
    }
}
