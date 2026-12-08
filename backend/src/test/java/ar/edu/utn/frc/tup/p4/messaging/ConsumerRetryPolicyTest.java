package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.messaging.ConsumerRetryPolicy;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Que fallas esperan mas antes del DLT y cuanto: una dependencia que no
 * responde crece hasta un tope; todo lo demas conserva la espera fija.
 */
class ConsumerRetryPolicyTest {

    private final MessagingProperties properties = new MessagingProperties();

    private static GatewayCallException gateway(GatewayCallException.Reason reason) {
        return new GatewayCallException(new GatewayCallException.Details(reason, "Courses",
                "GET parameters", null, "check Courses"), null);
    }

    private static List<Long> intervals(BackOff backOff) {
        BackOffExecution execution = backOff.start();
        List<Long> waits = new ArrayList<>();
        for (long next = execution.nextBackOff(); next != BackOffExecution.STOP; next = execution.nextBackOff()) {
            waits.add(next);
        }
        return waits;
    }

    @Test
    @DisplayName("Sin PAR-12 de Cursos, solo o dentro de la falla del listener, es una dependencia caida")
    void missingParametersAreATransientDependencyFailure() {
        assertTrue(ConsumerRetryPolicy.isTransientDependencyFailure(new LifeParametersUnavailableException()));
        assertTrue(ConsumerRetryPolicy.isTransientDependencyFailure(new ListenerExecutionFailedException(
                "listener failed", new LifeParametersUnavailableException())));
    }

    @Test
    @DisplayName("Una llamada al Gateway que no respondio (UNAVAILABLE) es transitoria, tambien envuelta")
    void anUnavailableGatewayCallIsTransient() {
        GatewayCallException unavailable = gateway(GatewayCallException.Reason.UNAVAILABLE);

        assertTrue(ConsumerRetryPolicy.isTransientDependencyFailure(unavailable));
        assertTrue(ConsumerRetryPolicy.isTransientDependencyFailure(
                new LifeParametersUnavailableException(unavailable)));
    }

    @Test
    @DisplayName("Un PAR-12 que fallo en el prefetch decide por la causa real, no por faltar")
    void aPrefetchedFailureIsJudgedByItsCause() {
        for (GatewayCallException.Reason reason : GatewayCallException.Reason.values()) {
            LifeParametersUnavailableException atPrefetch = new LifeParametersUnavailableException(gateway(reason));
            boolean transientFailure = ConsumerRetryPolicy.isTransientDependencyFailure(
                    new LifeParametersUnavailableException(atPrefetch));

            assertEquals(reason == GatewayCallException.Reason.UNAVAILABLE, transientFailure, reason.name());
        }
    }

    @Test
    @DisplayName("Cursos que contesta mal o rechaza no mejora esperando: espera fija")
    void otherGatewayReasonsAreNotTransient() {
        for (GatewayCallException.Reason reason : GatewayCallException.Reason.values()) {
            if (reason == GatewayCallException.Reason.UNAVAILABLE) {
                continue;
            }
            assertFalse(ConsumerRetryPolicy.isTransientDependencyFailure(gateway(reason)), reason.name());
            assertFalse(ConsumerRetryPolicy.isTransientDependencyFailure(
                    new LifeParametersUnavailableException(gateway(reason))), reason.name());
        }
    }

    @Test
    @DisplayName("Las demas fallas, y la falta de falla, no son una dependencia caida")
    void everythingElseIsNotTransient() {
        assertFalse(ConsumerRetryPolicy.isTransientDependencyFailure(null));
        assertFalse(ConsumerRetryPolicy.isTransientDependencyFailure(new IllegalStateException("database down")));
        assertFalse(ConsumerRetryPolicy.isTransientDependencyFailure(
                new LifeParametersUnavailableException(new IllegalArgumentException("bad persisted value"))));
        assertFalse(ConsumerRetryPolicy.isTransientDependencyFailure(new MalformedInboundEventException("x")));
    }

    @Test
    @DisplayName("Una dependencia caida espera 2, 4, 8, 16 y 30 s y corta al sumar un minuto")
    void dependencyFailuresBackOffExponentiallyUpToTheCap() {
        BackOff backOff = ConsumerRetryPolicy.backOffFor(properties, new LifeParametersUnavailableException());

        assertInstanceOf(ExponentialBackOff.class, backOff);
        assertEquals(List.of(2000L, 4000L, 8000L, 16000L, 30000L), intervals(backOff));
    }

    @Test
    @DisplayName("Cualquier otra falla conserva 3 intentos con 2 s fijos")
    void otherFailuresKeepTheFixedWait() {
        BackOff backOff = ConsumerRetryPolicy.backOffFor(properties, new IllegalStateException("database down"));

        assertInstanceOf(FixedBackOff.class, backOff);
        assertEquals(List.of(2000L, 2000L), intervals(backOff));
        assertEquals(List.of(2000L, 2000L), intervals(ConsumerRetryPolicy.backOffFor(properties, null)));
    }

    @Test
    @DisplayName("Los valores configurados mandan: inicio, factor, espera maxima y tope total")
    void configuredValuesApply() {
        properties.setDependencyRetryInitialMillis(100);
        properties.setDependencyRetryMultiplier(3.0);
        properties.setDependencyRetryMaxIntervalMillis(500);
        properties.setDependencyRetryMaxElapsedMillis(1000);

        BackOff backOff = ConsumerRetryPolicy.backOffFor(properties, new LifeParametersUnavailableException());

        assertEquals(List.of(100L, 300L, 500L, 500L), intervals(backOff));
    }
}
