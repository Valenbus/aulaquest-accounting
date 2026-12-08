package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.authz.AuthzProperties;
import ar.edu.utn.frc.tup.p4.authz.HttpServiceTokenProvider;
import ar.edu.utn.frc.tup.p4.authz.ServiceTokenProvider;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClientProperties;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.GatewayCallGuard;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.GatewayFailures;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.GatewayMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.RenewableServiceTokenProvider;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.ResilientGatewayCallGuard;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.RestGatewayClient;
import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Client to call other services, always through the Gateway (never through
 * Eureka nor straight to another service), with Accounting's own service
 * token, timeouts and the trace of the current work.
 */
@Configuration
public class GatewayClientConfig {

    /**
     * JDK HTTP client of the Gateway calls, closed with the application.
     * HTTP/1.1, like before: on http:// it would otherwise try an h2c
     * upgrade. No redirects: the Gateway never sends one, and following it
     * could carry the token or the cookie of a person somewhere else.
     * @param properties connect timeout
     * @return the client
     */
    @Bean(destroyMethod = "close")
    public HttpClient gatewayHttpClient(GatewayClientProperties properties) {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * HTTP client whose base URL is the Gateway.
     * @param properties Gateway URL and timeouts
     * @param tracePropagation trace of the current work
     * @param gatewayHttpClient JDK client with the connect timeout
     * @return the client shared by the token provider and the GatewayClient
     */
    @Bean
    public RestClient gatewayRestClient(GatewayClientProperties properties,
                                        TracePropagation tracePropagation,
                                        HttpClient gatewayHttpClient) {
        // The read timeout covers the whole answer, headers and body: with
        // SimpleClientHttpRequestFactory it was per socket read (#509).
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(gatewayHttpClient);
        requestFactory.setReadTimeout(properties.getReadTimeout());
        return RestClient.builder()
                .baseUrl(properties.getUrl())
                .requestFactory(requestFactory)
                .requestInterceptor(new TraceHeadersInterceptor(tracePropagation::currentTraceparent))
                .build();
    }

    // The starter's provider: a token per audience, scopes, person and
    // organization, renewable after a rejection. Without a secret each
    // request fails as CLIENT_NOT_CONFIGURED; the startup goes on.
    /**
     * Service tokens of Accounting.
     * @param gatewayRestClient client whose base URL is the Gateway
     * @param properties client id, secret and token path
     * @param meters registry where the provider counts cache hits and failures
     * @return the provider
     */
    @Bean
    public RenewableServiceTokenProvider serviceTokenProvider(RestClient gatewayRestClient,
                                                              GatewayClientProperties properties,
                                                              MeterRegistry meters) {
        if (!properties.hasClientSecret()) {
            ServiceTokenProvider missingSecret = (audience, scopes, onBehalfOf, organizationId) -> {
                throw GatewayFailures.failure(new Details(Reason.CLIENT_NOT_CONFIGURED, "Identity",
                        "POST " + properties.getTokenPath(), null,
                        "APP_CLIENT_SECRET is empty. Identity has to issue the Accounting client "
                                + "(seed-service-client-v2.sh) and the secret has to reach the service"), null);
            };
            return new RenewableServiceTokenProvider(() -> missingSecret);
        }
        AuthzProperties.ServiceToken token = new AuthzProperties.ServiceToken();
        token.setUrl(properties.getUrl() + properties.getTokenPath());
        token.setClientId(properties.getClientId());
        token.setClientSecret(properties.getClientSecret());
        return new RenewableServiceTokenProvider(
                () -> new HttpServiceTokenProvider(gatewayRestClient, token, Clock.systemUTC(), meters));
    }

    /**
     * Limit of calls in flight and circuit breaker per target service (#509, API-01).
     * @param properties limits and thresholds (app.gateway.*)
     * @param gatewayMetrics where each call is recorded
     * @return the guard every call to another service goes through
     */
    @Bean
    public GatewayCallGuard gatewayCallGuard(GatewayClientProperties properties, GatewayMetrics gatewayMetrics) {
        return new ResilientGatewayCallGuard(properties, gatewayMetrics);
    }

    /**
     * Port the domains use to call another service.
     * @param gatewayRestClient client whose base URL is the Gateway
     * @param serviceTokenProvider service tokens
     * @param gatewayCallGuard limit and circuit breaker per target service
     * @return the client
     */
    @Bean
    public GatewayClient gatewayClient(RestClient gatewayRestClient,
                                       RenewableServiceTokenProvider serviceTokenProvider,
                                       GatewayCallGuard gatewayCallGuard) {
        return new RestGatewayClient(gatewayRestClient, serviceTokenProvider, gatewayCallGuard);
    }
}
