package ar.edu.utn.frc.tup.p4.configs;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Verifies that production refuses to start with a blank platform address (issue #252). */
class ProductionEnvironmentGuardTest {

    @Test
    @DisplayName("con todas las direcciones resueltas, prod arranca")
    void startsWhenEveryAddressIsSet() {
        assertThatCode(() -> new ProductionEnvironmentGuard(complete()).afterPropertiesSet())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("una variable presente pero vacia corta el arranque, nombrando la property")
    void aBlankAddressStopsTheStart() {
        for (String key : ProductionEnvironmentGuard.REQUIRED_ADDRESSES) {
            MockEnvironment environment = complete().withProperty(key, "  ");

            assertThatThrownBy(() -> new ProductionEnvironmentGuard(environment).afterPropertiesSet())
                    .as("%s vacia dejaria el servicio vivo pero aislado", key)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(key);
        }
    }

    @Test
    @DisplayName("solo corre en prod: dev y los tests usan los defaults locales")
    void onlyGuardsTheProductionProfile() {
        assertThat(ProductionEnvironmentGuard.class.getAnnotation(Profile.class).value())
                .containsExactly("prod");
    }

    private static MockEnvironment complete() {
        return new MockEnvironment()
                .withProperty("eureka.client.service-url.defaultZone", "http://eureka:8761/eureka/")
                .withProperty("spring.kafka.bootstrap-servers", "event-bus:29092")
                .withProperty("spring.datasource.url", "jdbc:mysql://db:3306/accounting");
    }
}
