package ar.edu.utn.frc.tup.p4.exceptions;

import ar.edu.utn.frc.tup.p4.configs.AnalyticReadLimiter;
import ar.edu.utn.frc.tup.p4.configs.AnalyticReadMetrics;
import ar.edu.utn.frc.tup.p4.controllers.challenges.ChallengeReservationExceptionHandler;
import ar.edu.utn.frc.tup.p4.shared.AnalyticRead;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SCALE-04 (#528): a teacher or admin read without a place, or with a query past its cap, is the
 * same 503 as a saturated pool, never the generic 500.
 */
class AnalyticReadExceptionHandlerTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AnalyticReadMetrics metrics = new AnalyticReadMetrics(registry);
    // The global handler goes first in the list: the order comes from @Order, not from here.
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new FailingController())
            .addInterceptors(new AnalyticReadLimiter(1, Duration.ZERO, metrics))
            .setControllerAdvice(new GlobalExceptionHandler(), new AnalyticReadExceptionHandler(metrics))
            .build();

    @Test
    @DisplayName("sin lugar: 503 SERVICE_BUSY con Retry-After; la cuenta ya la hizo el limitador")
    void aReadWithoutAPlaceIsServiceBusy() throws Exception {
        mvc.perform(get("/api/accounting/busy"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "2"))
                .andExpect(jsonPath("$.error").value("SERVICE_BUSY"))
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
                .andExpect(jsonPath("$.params.retryAfterSeconds").value(2))
                .andExpect(jsonPath("$.message").value("The service is busy. Try again."));

        assertEquals(0, rejections());
    }

    /**
     * Review of #587: this handler is global, so it must never tie with the handlers scoped to a
     * controller (the challenge reservation answers Motor with its own body), and it still goes
     * before the global one, which would turn a timeout into a 500.
     */
    @Test
    @DisplayName("va despues de los handlers acotados por controller y antes del global")
    void runsAfterTheControllerScopedHandlersAndBeforeTheGlobalOne() {
        int analytic = orderOf(AnalyticReadExceptionHandler.class);
        int reservation = orderOf(ChallengeReservationExceptionHandler.class);
        int global = orderOf(GlobalExceptionHandler.class);

        assertTrue(analytic > reservation, "analytic " + analytic + " vs reservation " + reservation);
        assertTrue(analytic < global, "analytic " + analytic + " vs global " + global);
    }

    private static int orderOf(Class<?> advice) {
        Order order = advice.getAnnotation(Order.class);
        return order == null ? Ordered.LOWEST_PRECEDENCE : order.value();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/accounting/spring-timeout", "/api/accounting/jpa-timeout"})
    @DisplayName("consulta pasada de su tope: 503 SERVICE_BUSY, contada como timeout y sin el texto del driver")
    void aQueryPastItsCapIsServiceBusyAndCounted(String path) throws Exception {
        mvc.perform(get(path))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "2"))
                .andExpect(jsonPath("$.error").value("SERVICE_BUSY"))
                .andExpect(jsonPath("$.message").value("The service is busy. Try again."));

        assertEquals(1, registry.get(AnalyticReadMetrics.REJECTED).tag("reason", "timeout").counter().count());
    }

    @Test
    @DisplayName("un timeout de una ruta que no es analitica tambien es 503, pero no se cuenta")
    void aTimeoutOutsideTheAnalyticReadsIsNotCounted() throws Exception {
        mvc.perform(get("/api/accounting/other-timeout"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("SERVICE_BUSY"));

        assertEquals(0, rejections());
    }

    @Test
    @DisplayName("el lugar de una lectura cortada por su tope vuelve al limitador")
    void aReadCutByItsCapGivesItsPlaceBack() throws Exception {
        // One place only: the second read would be rejected if the first kept it.
        mvc.perform(get("/api/accounting/spring-timeout")).andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/accounting/spring-timeout")).andExpect(status().isServiceUnavailable());

        assertEquals(2, registry.get(AnalyticReadMetrics.REJECTED).tag("reason", "timeout").counter().count());
        assertEquals(0, registry.find(AnalyticReadMetrics.REJECTED).tag("reason", "busy").counters().stream()
                .mapToDouble(Counter::count).sum());
    }

    private double rejections() {
        return registry.find(AnalyticReadMetrics.REJECTED).counters().stream().mapToDouble(Counter::count).sum();
    }

    /** Throws what each test needs, as the limiter or a repository would. */
    @RestController
    static class FailingController {

        @GetMapping("/api/accounting/busy")
        String busy() {
            throw new AnalyticReadBusyException();
        }

        @AnalyticRead
        @GetMapping("/api/accounting/spring-timeout")
        String springTimeout() {
            throw new QueryTimeoutException("Statement cancelled due to timeout or client request");
        }

        @AnalyticRead
        @GetMapping("/api/accounting/jpa-timeout")
        String jpaTimeout() {
            throw new jakarta.persistence.QueryTimeoutException("Statement cancelled due to timeout or client request");
        }

        @GetMapping("/api/accounting/other-timeout")
        String otherTimeout() {
            throw new QueryTimeoutException("Statement cancelled due to timeout or client request");
        }
    }
}
