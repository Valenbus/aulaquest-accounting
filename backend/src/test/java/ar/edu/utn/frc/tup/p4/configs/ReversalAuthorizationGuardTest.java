package ar.edu.utn.frc.tup.p4.configs;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The coin reversal handler only starts while the person permissions are off (decision P6). */
class ReversalAuthorizationGuardTest {

    @Test
    void withThePermissionsOffTheReversalStarts() {
        assertDoesNotThrow(() -> new ReversalAuthorizationGuard(new MockEnvironment()).afterPropertiesSet());
        assertDoesNotThrow(() -> new ReversalAuthorizationGuard(
                new MockEnvironment().withProperty("authz.mode", "off")).afterPropertiesSet());
    }

    @Test
    void withShadowOrOnTheReversalDoesNotStartUntilItChecksThePermission() {
        for (String mode : new String[] {"shadow", "on"}) {
            ReversalAuthorizationGuard guard = new ReversalAuthorizationGuard(
                    new MockEnvironment().withProperty("authz.mode", mode));
            assertThrows(IllegalStateException.class, guard::afterPropertiesSet, mode);
        }
    }
}
