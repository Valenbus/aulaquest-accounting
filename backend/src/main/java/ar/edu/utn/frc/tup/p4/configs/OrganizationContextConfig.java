package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.services.accounts.OrganizationAssertionMetrics;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Registers the organization requirement on every business route. The public
 * health check is the only private-path route without one.
 */
@Configuration
@RequiredArgsConstructor
public class OrganizationContextConfig implements WebMvcConfigurer {

    /** Count of how services assert the organization. */
    private final OrganizationAssertionMetrics metrics;

    /** Base of every business route. */
    @Value("${app.api.private-path}")
    private String privatePath;

    /** The public health check, the only route without organization. */
    @Value("${app.api.public-path}")
    private String publicPath;

    /**
     * Requires the organization on the business routes.
     * @param registry MVC interceptor registry
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new OrganizationContextInterceptor(metrics))
                .addPathPatterns(privatePath + "/**")
                .excludePathPatterns(publicPath, publicPath + "/**");
    }
}
