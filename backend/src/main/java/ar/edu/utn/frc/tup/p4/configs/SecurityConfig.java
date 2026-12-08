package ar.edu.utn.frc.tup.p4.configs;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.firewall.RequestRejectedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import org.springframework.web.servlet.HandlerExceptionResolver;

import java.util.Arrays;

/**
 * Common Gateway header security.
 * The Gateway must be the only ingress to private routes. The only public
 * route is the health check under app.api.public-path; Prometheus reads the
 * management port, which is never published.
 */
@Configuration
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {
    private final GatewayIdentityFilter gatewayIdentityFilter;
    private final Environment environment;
    /** Public prefix; only the platform health check lives under it. */
    @Value("${app.api.public-path}")
    private String publicPath;

    @Bean
    FilterRegistrationBean<GatewayIdentityFilter> gatewayFilterRegistration() {
        FilterRegistrationBean<GatewayIdentityFilter> registration = new FilterRegistrationBean<>(gatewayIdentityFilter);
        registration.setEnabled(false);
        return registration;
    }

    // API-04: a URL the firewall rejects (a double slash, a semicolon, an
    // encoded dot) never reaches Spring MVC, and without this it answered the
    // default body of Spring Boot, without code nor request_id. It goes to the
    // same MVC resolver as the 401 and the 403. FilterChainProxy takes this
    // bean by type.
    /**
     * Answers a URL rejected by the firewall with ErrorApi.
     * @param errors MVC exception resolver, which reaches the advices
     * @return the handler of the rejected requests
     */
    @Bean
    RequestRejectedHandler requestRejectedHandler(
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        return (request, response, rejection) -> errors.resolveException(request, response, null, rejection);
    }

    /**
     * A request the chain rejects (401, 403) goes to the MVC exception
     * resolver, so GlobalExceptionHandler answers it with ErrorApi.
     * @param http security builder
     * @param errors MVC exception resolver, which reaches the advices
     * @return the filter chain
     * @throws Exception if the chain cannot be built
     */
    @Bean
    @SuppressWarnings("PMD.SignatureDeclareThrowsException")
    SecurityFilterChain securityFilterChain(HttpSecurity http,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) throws Exception {
        boolean dev = Arrays.asList(environment.getActiveProfiles()).contains("dev")
                || environment.getProperty("app.security.swagger-enabled", Boolean.class, false);
        http.csrf(csrf -> csrf.disable())
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint((request, response, failure) ->
                                errors.resolveException(request, response, null, failure))
                        .accessDeniedHandler((request, response, denial) ->
                                errors.resolveException(request, response, null, denial)))
                .authorizeHttpRequests(requests -> {
                    requests.requestMatchers(publicPath, publicPath + "/**").permitAll();
                    requests.requestMatchers("/actuator/health", "/actuator/health/**").permitAll();
                    requests.requestMatchers("/actuator/prometheus").permitAll();
                    requests.requestMatchers("/error").permitAll();
                    if (dev) {
                        requests.requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**")
                                .permitAll();
                    }
                    requests.anyRequest().authenticated();
                })
                .addFilterBefore(gatewayIdentityFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
