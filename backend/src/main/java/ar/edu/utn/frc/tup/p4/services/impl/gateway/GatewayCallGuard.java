package ar.edu.utn.frc.tup.p4.services.impl.gateway;

import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import java.util.function.Supplier;

/**
 * What runs around each call to another service (#509, API-01): in the
 * application, a limit of calls in flight and a circuit breaker per target
 * service (ResilientGatewayCallGuard).
 */
public interface GatewayCallGuard {

    /**
     * Runs one call to a target service, if the guard allows it.
     * @param target service of the call
     * @param call method and path template, for the message of a refusal
     * @param exchange the call itself
     * @param <T> type of the answer
     * @return the answer
     */
    <T> T call(ServiceTarget target, String call, Supplier<T> exchange);

    /**
     * A guard that only runs the call: no limit, no circuit, no metrics. For
     * a client built by hand outside the application, such as a unit test.
     * @return the guard
     */
    static GatewayCallGuard unguarded() {
        return new GatewayCallGuard() {
            @Override
            public <T> T call(ServiceTarget target, String call, Supplier<T> exchange) {
                return exchange.get();
            }
        };
    }
}
