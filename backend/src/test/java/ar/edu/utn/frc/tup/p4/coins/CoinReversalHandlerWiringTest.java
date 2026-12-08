package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.listeners.coins.CoinReversalInboundHandler;
import ar.edu.utn.frc.tup.p4.services.coins.CoinReversalRequestHandler;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinReversalReplyChannel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/** The coins reversal handler is off unless its flag is true. */
class CoinReversalHandlerWiringTest {

    private static final String FLAG = "app.coins.reversal-handler.enabled";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(CoinReversalRequestHandler.class, () -> mock(CoinReversalRequestHandler.class))
            .withBean(ProcessedEventRepository.class, () -> mock(ProcessedEventRepository.class))
            .withBean(OutboxEventPort.class, () -> mock(OutboxEventPort.class))
            .withBean(CoinReversalInboundHandler.class)
            .withBean(CoinReversalReplyChannel.class);

    @Test
    @DisplayName("without the flag the reversal beans are not created")
    void flagMissing() {
        runner.run(context -> {
            assertEquals(0, context.getBeansOfType(CoinReversalInboundHandler.class).size());
            assertEquals(0, context.getBeansOfType(CoinReversalReplyChannel.class).size());
        });
    }

    @Test
    @DisplayName("with the flag false the reversal beans are not created")
    void flagFalse() {
        runner.withPropertyValues(FLAG + "=false").run(context -> {
            assertEquals(0, context.getBeansOfType(CoinReversalInboundHandler.class).size());
            assertEquals(0, context.getBeansOfType(CoinReversalReplyChannel.class).size());
        });
    }

    @Test
    @DisplayName("with the flag true the reversal beans are created")
    void flagTrue() {
        runner.withPropertyValues(FLAG + "=true").run(context -> {
            assertEquals(1, context.getBeansOfType(CoinReversalInboundHandler.class).size());
            assertEquals(1, context.getBeansOfType(CoinReversalReplyChannel.class).size());
        });
    }
}
