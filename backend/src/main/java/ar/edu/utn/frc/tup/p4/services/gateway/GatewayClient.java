package ar.edu.utn.frc.tup.p4.services.gateway;

/**
 * Calls another service through the Gateway, never through Eureka. Failures
 * arrive as GatewayCallException with a reason the caller can act on, for
 * example failing closed if UNAVAILABLE.
 */
@SuppressWarnings("PMD.CommentSize") // each method documents four parameters, a type and the return
public interface GatewayClient {

    /**
     * Reads a resource of another service with Accounting's own service
     * token. For flows with no person behind them: startup, jobs, consumers.
     * @param target service, audience and scope of the call
     * @param uriTemplate path relative to the Gateway, with {placeholders}
     * @param responseType type the JSON body is read into
     * @param uriVariables values of the placeholders, in order
     * @param <T> type of the answer
     * @return the body, never null
     */
    <T> T get(ServiceTarget target, String uriTemplate, Class<T> responseType, Object... uriVariables);

    /**
     * Sends a JSON body to another service with Accounting's own service
     * token. For jobs and consumers, with no person behind.
     * @param target service, audience and scope of the call
     * @param uriTemplate path relative to the Gateway, with {placeholders}
     * @param requestBody object sent as the JSON body
     * @param responseType type the JSON body is read into
     * @param uriVariables values of the placeholders, in order
     * @param <T> type of the answer
     * @return the body, never null
     */
    <T> T post(ServiceTarget target, String uriTemplate, Object requestBody, Class<T> responseType,
               Object... uriVariables);

    /**
     * Reads a resource with the identity of whoever called Accounting. If a
     * person did, their token is forwarded as is, so the target applies the
     * person's own permissions; it never falls back to the service token.
     * If a service did, or there is no request (jobs, consumers), it calls
     * as a service, like get.
     * @param target service of the call; audience and scope only as a service
     * @param uriTemplate path relative to the Gateway, with {placeholders}
     * @param responseType type the JSON body is read into
     * @param uriVariables values of the placeholders, in order
     * @param <T> type of the answer
     * @return the body, never null
     */
    <T> T getForCurrentCaller(ServiceTarget target, String uriTemplate, Class<T> responseType,
                              Object... uriVariables);
}
