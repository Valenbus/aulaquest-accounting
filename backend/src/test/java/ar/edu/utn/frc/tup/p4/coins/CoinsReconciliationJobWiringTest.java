package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsReconciliationJob;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsReconciliationMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/** The job only exists when both of its flags are on. */
class CoinsReconciliationJobWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(BalanceReconciliationService.class, () -> mock(BalanceReconciliationService.class))
            .withBean(CoinsReconciliationMetrics.class,
                    () -> new CoinsReconciliationMetrics(new SimpleMeterRegistry()))
            .withBean(CoinsReconciliationJob.class);

    @Test
    @DisplayName("with both flags on the job is created")
    void bothFlagsOn() {
        runner.withPropertyValues("app.coins.reconciliation.enabled=true",
                        "app.coins.reconciliation.job-enabled=true")
                .run(context -> assertEquals(1, context.getBeansOfType(CoinsReconciliationJob.class).size()));
    }

    @Test
    @DisplayName("without the job flag, or with it off, the job is not created")
    void jobFlagOffOrMissing() {
        runner.withPropertyValues("app.coins.reconciliation.enabled=true")
                .run(context -> assertEquals(0, context.getBeansOfType(CoinsReconciliationJob.class).size()));
        runner.withPropertyValues("app.coins.reconciliation.enabled=true",
                        "app.coins.reconciliation.job-enabled=false")
                .run(context -> assertEquals(0, context.getBeansOfType(CoinsReconciliationJob.class).size()));
    }

    @Test
    @DisplayName("without the service flag the job is not created even if its own flag is on")
    void serviceFlagOff() {
        runner.withPropertyValues("app.coins.reconciliation.job-enabled=true")
                .run(context -> assertEquals(0, context.getBeansOfType(CoinsReconciliationJob.class).size()));
    }
}
