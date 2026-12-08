package ar.edu.utn.frc.tup.p4.gateway;

import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClientProperties;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.time.Duration;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The durations of the guard (#509) fail the validation of app.gateway.* with a clear message,
 * not later inside the builders of Resilience4j (review of #592).
 */
class GatewayClientPropertiesTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void createValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        factory.close();
    }

    @Test
    @DisplayName("the defaults are valid")
    void theDefaultsAreValid() {
        assertEquals(Set.of(), invalidFields(properties -> { }));
    }

    @Test
    @DisplayName("a negative wait for a slot is invalid; zero fails right away and is valid")
    void theWaitForASlotIsNeverNegative() {
        assertEquals(Set.of(), invalidFields(properties -> properties.setConcurrentCallWait(Duration.ZERO)));
        assertTrue(invalidFields(properties -> properties.setConcurrentCallWait(Duration.ofMillis(-1)))
                .contains("concurrentCallWait"));
    }

    @Test
    @DisplayName("the slow-call threshold and the open time need at least a millisecond")
    void theCircuitDurationsArePositive() {
        assertTrue(invalidFields(properties -> properties.setCircuitSlowCall(Duration.ZERO))
                .contains("circuitSlowCall"));
        assertTrue(invalidFields(properties -> properties.setCircuitOpenDuration(Duration.ofSeconds(-1)))
                .contains("circuitOpenDuration"));
    }

    private static Set<String> invalidFields(Consumer<GatewayClientProperties> change) {
        GatewayClientProperties properties = new GatewayClientProperties();
        change.accept(properties);
        return validator.validate(properties).stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .collect(Collectors.toSet());
    }
}
