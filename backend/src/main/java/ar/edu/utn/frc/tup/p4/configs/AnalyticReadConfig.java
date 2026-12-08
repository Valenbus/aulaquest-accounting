package ar.edu.utn.frc.tup.p4.configs;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Duration;

/**
 * Registers the limit of teacher and admin reads (SCALE-04, #528) on the
 * business routes. The limiter only acts on handlers marked with
 * {@link ar.edu.utn.frc.tup.p4.shared.AnalyticRead}.
 */
@Configuration
public class AnalyticReadConfig implements WebMvcConfigurer {

    /**
     * The one limiter of the instance: its places are shared by every analytic
     * route.
     */
    private final AnalyticReadLimiter limiter;

    /** Base of every business route. */
    private final String privatePath;

    /**
     * Creates the limiter from the configuration.
     * @param maxConcurrent analytic reads that may run at once
     * @param permitWait how long a read waits for a place
     * @param basePath base of every business route
     * @param metrics count of the reads rejected
     */
    public AnalyticReadConfig(@Value("${app.analytics.max-concurrent:6}") int maxConcurrent,
                              @Value("${app.analytics.permit-wait:1s}") Duration permitWait,
                              @Value("${app.api.private-path}") String basePath,
                              AnalyticReadMetrics metrics) {
        this.limiter = new AnalyticReadLimiter(maxConcurrent, permitWait, metrics);
        this.privatePath = basePath;
    }

    // Limite conocido (revision de #587): la plaza se toma antes de validar al
    // docente contra Cursos, que corre en el service. Con Cursos lento,
    // max-concurrent lecturas pueden tener todas las plazas esperandolo sin
    // usar una conexion, y las demas reciben SERVICE_BUSY en vez del error de
    // la dependencia.
    /**
     * Adds the limiter to the business routes, after the other interceptors: a
     * person without organization gets the 404 first and never takes a place.
     * The role and permission checks run later, around the controller method,
     * so a caller they reject holds a place only until that answer, and gives
     * it back in afterCompletion.
     * @param registry MVC interceptor registry
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(limiter).addPathPatterns(privatePath + "/**").order(Ordered.LOWEST_PRECEDENCE);
    }
}
