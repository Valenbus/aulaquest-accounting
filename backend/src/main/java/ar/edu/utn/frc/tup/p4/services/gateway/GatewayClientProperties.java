package ar.edu.utn.frc.tup.p4.services.gateway;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the client that calls other services through the Gateway.
 * The platform template injects GATEWAY_URL, APP_CLIENT_ID and
 * APP_CLIENT_SECRET. A missing secret does not stop the service: the first
 * call fails with a clear message instead.
 */
@Getter
@Setter
@NoArgsConstructor
@Component
@Validated
@ConfigurationProperties(prefix = "app.gateway")
public class GatewayClientProperties {

    /** Seconds to open a connection if nobody configures another value. */
    private static final long DEFAULT_CONNECT_SECONDS = 2L;

    /** Seconds to wait for an answer if nobody configures another value. */
    private static final long DEFAULT_READ_SECONDS = 5L;

    /** Upper bound of the percentages. */
    private static final int PERCENT = 100;

    /** At most 20 of the 50 request threads waiting on one service. */
    private static final int DEFAULT_MAX_CONCURRENT_CALLS = 20;

    /** A short wait smooths a burst without holding the thread. */
    private static final long DEFAULT_CONCURRENT_WAIT_MILLIS = 100L;

    /** Half of the window failing opens the circuit. */
    private static final int DEFAULT_FAILURE_RATE = 50;

    /** Seconds after which a call counts as slow. */
    private static final long DEFAULT_SLOW_CALL_SECONDS = 3L;

    /** Most of the window being slow opens the circuit. */
    private static final int DEFAULT_SLOW_CALL_RATE = 80;

    /** Last calls the circuit looks at. */
    private static final int DEFAULT_WINDOW = 20;

    /** Calls needed before the circuit can open. */
    private static final int DEFAULT_MINIMUM_CALLS = 10;

    /** Seconds an open circuit refuses calls. */
    private static final long DEFAULT_OPEN_SECONDS = 15L;

    /** Trial calls of a half-open circuit, few so a rare target recovers. */
    private static final int DEFAULT_HALF_OPEN_CALLS = 3;

    /** Base URL of the Gateway. Never a service resolved through Eureka. */
    @NotBlank
    private String url = "http://api-gateway:8080";

    /** Client id issued by Identity: the serviceId of Accounting. */
    @NotBlank
    private String clientId = "accounting-service";

    /** Client secret issued by Identity. Never logged. */
    private String clientSecret = "";

    /** Path of the token endpoint, relative to the Gateway. */
    @NotBlank
    private String tokenPath = "/api/users/public/auth/token";

    /** Maximum time to open a connection. */
    @NotNull
    private Duration connectTimeout = Duration.ofSeconds(DEFAULT_CONNECT_SECONDS);

    /**
     * Maximum time for the whole answer, headers and body
     * (JdkClientHttpRequestFactory): a service that sends the body slowly
     * cannot hold a thread longer than this.
     */
    @NotNull
    private Duration readTimeout = Duration.ofSeconds(DEFAULT_READ_SECONDS);

    /**
     * Calls in flight to one target service at the same time (#509). The
     * rest fail at once as UNAVAILABLE: a slow service never takes every
     * request thread.
     */
    @Min(1)
    private int maxConcurrentCalls = DEFAULT_MAX_CONCURRENT_CALLS;

    /** How long a call waits for a free slot before failing; zero fails right away. */
    @NotNull
    @DurationMin(millis = 0)
    private Duration concurrentCallWait = Duration.ofMillis(DEFAULT_CONCURRENT_WAIT_MILLIS);

    /** Failed calls, in percent of the window, that open the circuit. */
    @Min(1)
    @Max(PERCENT)
    private int circuitFailureRate = DEFAULT_FAILURE_RATE;

    /** A call slower than this counts as slow, even if it answers. */
    @NotNull
    @DurationMin(millis = 1)
    private Duration circuitSlowCall = Duration.ofSeconds(DEFAULT_SLOW_CALL_SECONDS);

    /** Slow calls, in percent of the window, that open the circuit. */
    @Min(1)
    @Max(PERCENT)
    private int circuitSlowCallRate = DEFAULT_SLOW_CALL_RATE;

    /** Last calls of a target service the circuit looks at. */
    @Min(1)
    private int circuitWindow = DEFAULT_WINDOW;

    /** Calls needed in the window before the circuit can open. */
    @Min(1)
    private int circuitMinimumCalls = DEFAULT_MINIMUM_CALLS;

    /** How long an open circuit refuses calls before letting a few through again. */
    @NotNull
    @DurationMin(millis = 1)
    private Duration circuitOpenDuration = Duration.ofSeconds(DEFAULT_OPEN_SECONDS);

    /** Trial calls a half-open circuit lets through before deciding. */
    @Min(1)
    private int circuitHalfOpenCalls = DEFAULT_HALF_OPEN_CALLS;

    /**
     * Tells whether Identity already issued the client secret.
     * @return true if a secret is configured
     */
    public boolean hasClientSecret() {
        return clientSecret != null && !clientSecret.isBlank();
    }
}
