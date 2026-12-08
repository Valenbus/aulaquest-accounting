package ar.edu.utn.frc.tup.p4.configs;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

// Decision P6 of docs/identity-adoption-plan.md. The reversal command carries the
// actor and its role in its payload, and Kafka has no ACL per producer, so "only
// an ADMIN" is a role anyone could write. That is acceptable only while the
// person permissions are off: with shadow or on, a reversal has to check the
// actor's accounting.coins.reverse with Users first (list in the plan, P6).
/**
 * Stops a start with the coin reversal handler on and the authz-starter not in
 * off mode, until the reversal checks the actor's permission.
 */
@Component
@ConditionalOnProperty(name = "app.coins.reversal-handler.enabled", havingValue = "true")
@RequiredArgsConstructor
public class ReversalAuthorizationGuard implements InitializingBean {

    /** Resolved configuration of the running profile. */
    private final Environment environment;

    /**
     * Fails the start when the reversal handler is on and authz.mode is not off.
     * @throws IllegalStateException naming both properties
     */
    @Override
    public void afterPropertiesSet() {
        String mode = environment.getProperty("authz.mode", "off");
        if (!"off".equalsIgnoreCase(mode.trim())) {
            throw new IllegalStateException("app.coins.reversal-handler.enabled=true needs authz.mode=off (it is "
                    + mode + "): the reversal still trusts the role in its payload instead of the actor's "
                    + "accounting.coins.reverse permission.");
        }
    }
}
