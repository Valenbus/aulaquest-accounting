package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.exceptions.AnalyticReadBusyException;
import ar.edu.utn.frc.tup.p4.shared.AnalyticRead;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

// SCALE-04 (#528): las lecturas de docentes y ADMIN (economia de la cohorte,
// movimientos, ajustes de la organizacion, reportes de conciliacion) comparten
// el pool con las reservas y los consumidores de Kafka. Este tope es cuantas
// corren a la vez: cada una toma como mucho una conexion por vez, asi que nunca
// se llevan mas que max-concurrent de las de HTTP. Es un tope de la instancia,
// no por persona ni por cohorte. Espera permit-wait un lugar, sin conexion
// tomada, porque un panel pide varias lecturas juntas.
/**
 * Lets only a fixed number of {@link AnalyticRead} endpoints run at a time.
 * Every other route passes untouched.
 */
@Slf4j
public class AnalyticReadLimiter implements HandlerInterceptor {

    /**
     * Request attribute set when this request holds a place, so only that one
     * gives it back.
     */
    static final String PERMIT_ATTRIBUTE = AnalyticReadLimiter.class.getName() + ".permit";

    /** Fewest places: with none, every analytic read would be rejected. */
    private static final int MIN_PLACES = 1;

    /**
     * The places; fair, so a waiting read is not passed over by one that just
     * arrived.
     */
    private final Semaphore permits;
    /** How long a read waits for a place. */
    private final long waitNanos;
    /** Count of the reads rejected. */
    private final AnalyticReadMetrics metrics;

    /**
     * Creates the limiter.
     * @param maxConcurrent analytic reads that may run at once, at least 1
     * @param wait how long a read waits for a place, zero or more
     * @param rejections count of the reads rejected
     */
    public AnalyticReadLimiter(int maxConcurrent, Duration wait, AnalyticReadMetrics rejections) {
        if (maxConcurrent < MIN_PLACES) {
            throw new IllegalArgumentException("app.analytics.max-concurrent must be at least 1");
        }
        if (wait.isNegative()) {
            throw new IllegalArgumentException("app.analytics.permit-wait cannot be negative");
        }
        this.permits = new Semaphore(maxConcurrent, true);
        this.waitNanos = wait.toNanos();
        this.metrics = rejections;
    }

    /**
     * Takes a place for an analytic read, or rejects it once the wait is over.
     * @param request incoming request
     * @param response outgoing response
     * @param handler the matched handler
     * @return true when the request goes on
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!isAnalytic(handler)) {
            return true;
        }
        if (!acquire()) {
            // Interrumpido no es falta de lugar: no se cuenta como busy.
            if (!Thread.currentThread().isInterrupted()) {
                metrics.countRejection(AnalyticReadMetrics.Reason.BUSY);
                log.warn("Analytic read rejected {} {}: every place is taken", request.getMethod(),
                        request.getRequestURI());
            }
            throw new AnalyticReadBusyException();
        }
        request.setAttribute(PERMIT_ATTRIBUTE, Boolean.TRUE);
        return true;
    }

    /**
     * Whether this request holds a place: it is an analytic read that got in.
     * @param request the request
     * @return true between preHandle and afterCompletion of an admitted read
     */
    public static boolean holdsPlace(HttpServletRequest request) {
        return request.getAttribute(PERMIT_ATTRIBUTE) != null;
    }

    // Un hilo interrumpido mientras espera (un apagado) no consigue lugar: se
    // le restaura la marca y el pedido responde el mismo 503, no un 500.
    private boolean acquire() {
        try {
            return permits.tryAcquire(waitNanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Gives the place back, however the read ended.
     * @param request incoming request
     * @param response outgoing response
     * @param handler the matched handler
     * @param ex the exception of the handler, if any
     */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                                Exception ex) {
        if (holdsPlace(request)) {
            request.removeAttribute(PERMIT_ATTRIBUTE);
            permits.release();
        }
    }

    /**
     * Places free right now, for the tests.
     * @return free places
     */
    int availablePermits() {
        return permits.availablePermits();
    }

    private static boolean isAnalytic(Object handler) {
        return handler instanceof HandlerMethod method && method.hasMethodAnnotation(AnalyticRead.class);
    }
}
