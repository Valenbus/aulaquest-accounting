package ar.edu.utn.frc.tup.p4.services.impl.gateway;

import ar.edu.utn.frc.tup.p4.authz.ServiceTokenProvider;
import ar.edu.utn.frc.tup.p4.authz.ServiceTokenUnavailableException;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import com.fasterxml.jackson.core.JsonProcessingException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.util.WebUtils;

/**
 * GatewayClient over Spring's RestClient. As a service it sends Accounting's
 * token for the organization of the work (never another, never none); for a
 * person it forwards the fu_at cookie. Each failure becomes a logged
 * GatewayCallException that says what to check.
 */
@Slf4j
@SuppressWarnings("PMD.GodClass") // the one adapter for every outgoing HTTP call
public class RestGatewayClient implements GatewayClient {

    /** Cookie where the Gateway expects the token of a person. */
    private static final String PERSON_COOKIE = "fu_at";

    /** Header with the kind of principal the Gateway authenticated. */
    private static final String PRINCIPAL_TYPE_HEADER = "X-Principal-Type";

    /** Principal type of a person, as the Gateway sends it. */
    private static final String PERSON_PRINCIPAL = "user";

    /** Client whose base URL is the Gateway and that propagates the trace. */
    private final RestClient restClient;

    /** Shared service tokens: one per audience, scopes, person and organization. */
    private final ServiceTokenProvider tokens;

    /** The same tokens, renewable after the Gateway rejects one; null if not. */
    private final RenewableServiceTokenProvider renewable;

    /** Limit of calls in flight and circuit breaker per target service (#509). */
    private final GatewayCallGuard guard;

    /**
     * Client whose tokens cannot be renewed: a rejected token is not retried.
     * @param gatewayRestClient client whose base URL is the Gateway
     * @param serviceTokens service tokens
     */
    public RestGatewayClient(RestClient gatewayRestClient, ServiceTokenProvider serviceTokens) {
        this(gatewayRestClient, serviceTokens, null, GatewayCallGuard.unguarded());
    }

    /**
     * Client that renews the tokens and retries once when the Gateway rejects one.
     * @param gatewayRestClient client whose base URL is the Gateway
     * @param renewableTokens renewable service tokens
     */
    public RestGatewayClient(RestClient gatewayRestClient, RenewableServiceTokenProvider renewableTokens) {
        this(gatewayRestClient, renewableTokens, renewableTokens, GatewayCallGuard.unguarded());
    }

    /**
     * Client of the application: renews the tokens and runs each call
     * through the guard, so a slow service cannot take every request thread.
     * @param gatewayRestClient client whose base URL is the Gateway
     * @param renewableTokens renewable service tokens
     * @param callGuard limit of calls in flight and circuit breaker per target service
     */
    public RestGatewayClient(RestClient gatewayRestClient, RenewableServiceTokenProvider renewableTokens,
                             GatewayCallGuard callGuard) {
        this(gatewayRestClient, renewableTokens, renewableTokens, callGuard);
    }

    private RestGatewayClient(RestClient client, ServiceTokenProvider provider,
                              RenewableServiceTokenProvider renewal, GatewayCallGuard callGuard) {
        this.restClient = client;
        this.tokens = provider;
        this.renewable = renewal;
        this.guard = callGuard;
    }

    /** Whose credentials a call carries. */
    private enum Mode {
        /** Accounting's own service token. */
        SERVICE,
        /** The token of the person who called Accounting. */
        PERSON
    }

    /**
     * What goes out in one call.
     * @param method HTTP method
     * @param body JSON body, null if none
     * @param uriTemplate path with its placeholders
     */
    private record Request(HttpMethod method, Object body, String uriTemplate) {
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public <T> T get(ServiceTarget target, String uriTemplate, Class<T> responseType, Object... uriVariables) {
        try {
            return asService(target, HttpMethod.GET, null, uriTemplate, responseType, uriVariables);
        } catch (GatewayCallException e) {
            throw logged(e);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public <T> T post(ServiceTarget target, String uriTemplate, Object requestBody, Class<T> responseType,
                      Object... uriVariables) {
        try {
            return asService(target, HttpMethod.POST, requestBody, uriTemplate, responseType, uriVariables);
        } catch (GatewayCallException e) {
            throw logged(e);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public <T> T getForCurrentCaller(ServiceTarget target, String uriTemplate, Class<T> responseType,
                                     Object... uriVariables) {
        Optional<HttpServletRequest> personRequest = currentPersonRequest();
        if (personRequest.isEmpty()) {
            return get(target, uriTemplate, responseType, uriVariables);
        }
        try {
            return asPerson(personRequest.get(), target, uriTemplate, responseType, uriVariables);
        } catch (GatewayCallException e) {
            throw logged(e);
        }
    }

    private GatewayCallException logged(GatewayCallException e) {
        if (e.getReason() == Reason.CLIENT_NOT_CONFIGURED || e.getReason() == Reason.CALLER_TOKEN_MISSING) {
            log.error("{}", e.getMessage());
        } else {
            log.warn("{}", e.getMessage());
        }
        return e;
    }

    private <T> T asService(ServiceTarget target, HttpMethod method, Object requestBody, String uriTemplate,
                            Class<T> responseType, Object... uriVariables) {
        Request outgoing = new Request(method, requestBody, uriTemplate);
        UUID organizationId = organizationOf(target, method.name() + " " + uriTemplate);
        String token = tokenFor(target, organizationId);
        try {
            return asServiceWith(token, target, outgoing, responseType, uriVariables);
        } catch (GatewayCallException e) {
            // A rejected token (rotated secret, revoked client) is renewed
            // once, and only for the organization of this call.
            if (renewable == null || e.getReason() != Reason.UNAUTHORIZED) {
                throw e;
            }
            renewable.renew(target.audience(), List.of(target.scope()), organizationId, token);
            return asServiceWith(tokenFor(target, organizationId), target, outgoing, responseType, uriVariables);
        }
    }

    private <T> T asServiceWith(String token, ServiceTarget target, Request outgoing, Class<T> responseType,
                                Object... uriVariables) {
        return exchange(target, outgoing, responseType, uriVariables, Mode.SERVICE,
                headers -> headers.setBearerAuth(token));
    }

    // The organization of the validated work context: the Gateway header,
    // the Kafka message or the row a job opened; never a body, a query or a
    // default. Without one the call fails closed.
    private static UUID organizationOf(ServiceTarget target, String call) {
        return OrganizationContext.current().map(UUID::fromString).orElseThrow(
                () -> GatewayFailures.failure(new Details(Reason.CLIENT_NOT_CONFIGURED, target.displayName(), call,
                        null, "there is no organization in the work context: a service call always runs "
                        + "for one organization, taken from the request, the message or the row"), null));
    }

    private String tokenFor(ServiceTarget target, UUID organizationId) {
        try {
            return tokens.token(target.audience(), List.of(target.scope()), null, organizationId);
        } catch (ServiceTokenUnavailableException e) {
            throw GatewayFailures.failure(new Details(Reason.UNAVAILABLE, "Identity (token for "
                    + target.displayName() + ")", "POST token", null, "the token endpoint did not issue a token for "
                    + "audience '" + target.audience() + "' and scope '" + target.scope() + "'. Check "
                    + "APP_CLIENT_SECRET, that the scope is in Accounting's needs and has organization_assert "
                    + "in the platform registry, or try again later"), e);
        }
    }

    private <T> T asPerson(HttpServletRequest request, ServiceTarget target, String uriTemplate,
                           Class<T> responseType, Object... uriVariables) {
        Cookie cookie = WebUtils.getCookie(request, PERSON_COOKIE);
        if (cookie == null || cookie.getValue() == null || cookie.getValue().isBlank()) {
            throw GatewayFailures.failure(new Details(Reason.CALLER_TOKEN_MISSING, target.displayName(),
                    "GET " + uriTemplate, null, "a person called Accounting but the request has no "
                    + PERSON_COOKIE + " cookie: it did not come through the Gateway, or the Gateway stopped "
                    + "forwarding it. Accounting never falls back to its own service token here"), null);
        }
        String personToken = PERSON_COOKIE + "=" + cookie.getValue();
        return exchange(target, new Request(HttpMethod.GET, null, uriTemplate), responseType, uriVariables,
                Mode.PERSON, headers -> headers.add(HttpHeaders.COOKIE, personToken));
    }

    // Only the call to the target goes through the guard: the token is cached
    // and an outage of Identity must not open the circuit of the target.
    private <T> T exchange(ServiceTarget target, Request outgoing, Class<T> responseType,
                           Object[] uriVariables, Mode mode, Consumer<HttpHeaders> credentials) {
        String call = outgoing.method().name() + " " + outgoing.uriTemplate();
        return guard.call(target, call,
                () -> unguardedExchange(target, outgoing, responseType, uriVariables, mode, credentials));
    }

    private <T> T unguardedExchange(ServiceTarget target, Request outgoing, Class<T> responseType,
                                    Object[] uriVariables, Mode mode, Consumer<HttpHeaders> credentials) {
        String uriTemplate = outgoing.uriTemplate();
        String call = outgoing.method().name() + " " + uriTemplate;
        T body;
        try {
            RestClient.RequestBodySpec request = restClient.method(outgoing.method())
                    .uri(uriTemplate, uriVariables)
                    .headers(credentials);
            if (outgoing.body() != null) {
                request = request.contentType(MediaType.APPLICATION_JSON).body(outgoing.body());
            }
            body = request.retrieve().body(responseType);
        } catch (RestClientResponseException e) {
            throw answered(e, target, call, mode);
        } catch (ResourceAccessException e) {
            throw GatewayFailures.failure(new Details(Reason.UNAVAILABLE, target.displayName(), call, null,
                    target.displayName() + " did not answer in time or refused the connection ("
                            + GatewayFailures.rootCauseName(e) + "). It is transient: try again later"), e);
        } catch (RestClientException | HttpMessageConversionException e) {
            if (isCutWhileReading(e)) {
                throw GatewayFailures.failure(new Details(Reason.UNAVAILABLE, target.displayName(), call, null,
                        target.displayName() + " did not finish its answer in time or the connection broke ("
                                + GatewayFailures.rootCauseName(e) + "). It is transient: try again later"), e);
            }
            // A type the converter cannot build is not a RestClientException.
            throw GatewayFailures.failure(new Details(Reason.BAD_RESPONSE, target.displayName(), call, null,
                    "the answer could not be read as " + responseType.getSimpleName()), e);
        }
        if (body == null) {
            throw GatewayFailures.failure(new Details(Reason.BAD_RESPONSE, target.displayName(), call, null,
                    target.displayName() + " answered without a body"), null);
        }
        return body;
    }

    // An IOException anywhere in the chain is the transport (the read timeout
    // closed the stream, or the connection broke), not a bad body. Reading
    // JSON, Jackson 3 wraps it in JacksonIOException and the converter in
    // HttpMessageNotReadableException (review of #592). A Jackson 3 parse
    // error is not an IOException; Jackson 2's still is, so it stops here.
    private static boolean isCutWhileReading(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof JsonProcessingException) {
                return false;
            }
            if (cause instanceof IOException) {
                return true;
            }
        }
        return false;
    }

    private GatewayCallException answered(RestClientResponseException e, ServiceTarget target, String call,
                                          Mode mode) {
        int status = e.getStatusCode().value();
        if (status == HttpStatus.UNAUTHORIZED.value()) {
            return unauthorized(e, target, call, mode);
        }
        Reason reason = GatewayFailures.reasonFor(status);
        String hint = switch (reason) {
            case FORBIDDEN -> mode == Mode.PERSON
                    ? target.displayName() + " denied it to this person ("
                            + GatewayFailures.problemType(e) + "): the person has no access to that resource"
                    : "the Gateway or " + target.displayName() + " denied it ("
                            + GatewayFailures.problemType(e) + "). invalid-audience means the audience is not '"
                            + target.audience() + "'; otherwise check that scope '" + target.scope()
                            + "' is in Accounting's needs in the platform registry";
            case NOT_FOUND -> GatewayFailures.isRouteMissing(e)
                    ? "the Gateway has no route to " + target.displayName()
                            + ": it is not registered in Eureka or not in the Gateway allowlist"
                    : target.displayName() + " does not have that resource";
            case UNAVAILABLE -> target.displayName() + " is " + GatewayFailures.transientDetail(e)
                    + ". It is transient: try again later";
            default -> target.displayName() + " gave an unexpected answer";
        };
        return GatewayFailures.answeredFailure(new Details(reason, target.displayName(), call, status, hint), e);
    }

    private GatewayCallException unauthorized(RestClientResponseException e, ServiceTarget target, String call,
                                              Mode mode) {
        int status = HttpStatus.UNAUTHORIZED.value();
        if (mode == Mode.PERSON) {
            return GatewayFailures.answeredFailure(new Details(Reason.CALLER_UNAUTHENTICATED, target.displayName(),
                    call, status, "the Gateway rejected the person's session (" + GatewayFailures.problemType(e)
                    + "): it expired or was closed, so the person has to sign in again"), e);
        }
        if (GatewayFailures.isTokenRejectedByGateway(e)) {
            return GatewayFailures.answeredFailure(new Details(Reason.UNAUTHORIZED, target.displayName(), call,
                    status, "the Gateway rejected the service token. It is renewed once; if it keeps failing, "
                    + "check that the Accounting client is active and that APP_CLIENT_SECRET is the current one"),
                    e);
        }
        return GatewayFailures.answeredFailure(new Details(Reason.FORBIDDEN, target.displayName(), call, status,
                target.displayName() + " refused Accounting's service token: check the requested resource, "
                        + "audience and scopes; use getForCurrentCaller only for resources that answer for the "
                        + "authenticated person"), e);
    }

    private static Optional<HttpServletRequest> currentPersonRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            if (PERSON_PRINCIPAL.equalsIgnoreCase(request.getHeader(PRINCIPAL_TYPE_HEADER))) {
                return Optional.of(request);
            }
        }
        return Optional.empty();
    }
}
