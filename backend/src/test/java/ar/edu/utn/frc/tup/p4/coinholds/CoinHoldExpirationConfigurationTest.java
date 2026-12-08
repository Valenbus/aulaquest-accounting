package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.CoinHoldExpirationConfiguration;
import ar.edu.utn.frc.tup.p4.configs.CoinHoldsConfiguration;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldExpirationService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldEventWriter;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldExpirationScheduler;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.PlatformTransactionManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * The coin hold expiration job exists only with app.holds.expiration.enabled, and does not
 * need Market's hold commands: with app.holds.commands.enabled off it still starts.
 */
class CoinHoldExpirationConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(CoinHoldExpirationConfiguration.class, CoinHoldsConfiguration.class)
            .withBean(AccountAccessService.class, () -> mock(AccountAccessService.class))
            .withBean(CoinHoldRepository.class, () -> mock(CoinHoldRepository.class))
            .withBean(CoinHoldEventWriter.class, () -> mock(CoinHoldEventWriter.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
            .withBean(AuditLogger.class, AuditLogger::new)
            .withBean(CoinHoldMetrics.class, () -> new CoinHoldMetrics(new SimpleMeterRegistry()))
            .withPropertyValues("app.holds.commands.enabled=false");

    @Test
    void withoutTheFlagThereIsNoJob() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(CoinHoldExpirationScheduler.class);
            assertThat(context).doesNotHaveBean(CoinHoldExpirationService.class);
        });
    }

    @Test
    void withTheFlagTheJobStartsWhileTheCommandsStayOff() {
        runner.withPropertyValues("app.holds.expiration.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(CoinHoldExpirationScheduler.class);
            assertThat(context).hasSingleBean(CoinHoldExpirationService.class);
            assertThat(context).doesNotHaveBean(HoldTransactionService.class);
        });
    }

    @Test
    void aNonPositiveBatchSizeStopsTheStartup() {
        runner.withPropertyValues("app.holds.expiration.enabled=true", "app.holds.expiration-batch-size=0")
                .run(context -> assertThat(context).hasFailed());
    }
}
