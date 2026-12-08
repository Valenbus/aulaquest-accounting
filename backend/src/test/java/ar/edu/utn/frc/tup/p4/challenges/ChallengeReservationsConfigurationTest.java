package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.configs.ChallengeReservationsConfiguration;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeReservationMetrics;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * Turning the reservations flag on without the modules it runs over must stop
 * the startup with a message that names the missing flag, not with a bare
 * NoSuchBeanDefinitionException.
 */
class ChallengeReservationsConfigurationTest {

    private final ChallengeReservationsConfiguration configuration = new ChallengeReservationsConfiguration();
    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final ChallengeSettlementService settlements = mock(ChallengeSettlementService.class);
    private final ChallengeReservationMetrics metrics = new ChallengeReservationMetrics(new SimpleMeterRegistry());

    @Test
    void withoutLifeHoldsTheStartupFailsNamingThatFlag() {
        assertThatThrownBy(() -> configuration.challengeReservationService(accounts, settlements,
                absent(LifeHoldTransactionService.class),
                present(InventoryItemService.class, mock(InventoryItemService.class)), metrics))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.lifeholds.enabled=true");
    }

    @Test
    void withoutTheInventoryWriterTheStartupFailsNamingThatFlag() {
        assertThatThrownBy(() -> configuration.challengeReservationService(accounts, settlements,
                present(LifeHoldTransactionService.class, mock(LifeHoldTransactionService.class)),
                absent(InventoryItemService.class), metrics))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.inventory.writer.enabled=true");
    }

    @Test
    void withEveryModuleOnTheServiceIsBuilt() {
        ChallengeReservationService service = configuration.challengeReservationService(accounts, settlements,
                present(LifeHoldTransactionService.class, mock(LifeHoldTransactionService.class)),
                present(InventoryItemService.class, mock(InventoryItemService.class)), metrics);

        assertThat(service).isNotNull();
    }

    private static <T> ObjectProvider<T> absent(Class<T> type) {
        return new StaticListableBeanFactory().getBeanProvider(type);
    }

    private static <T> ObjectProvider<T> present(Class<T> type, T bean) {
        return new StaticListableBeanFactory(Map.of("bean", bean)).getBeanProvider(type);
    }
}
