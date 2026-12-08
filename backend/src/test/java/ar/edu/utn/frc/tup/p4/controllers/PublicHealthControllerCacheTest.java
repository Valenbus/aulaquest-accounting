package ar.edu.utn.frc.tup.p4.controllers;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.actuate.endpoint.IndicatedHealthDescriptor;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.contributor.Status;
import org.springframework.http.HttpStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** API-02: el ping publico no recalcula el health en cada llamada. */
class PublicHealthControllerCacheTest {

    private final HealthEndpoint endpoint = mock(HealthEndpoint.class);
    private final AtomicLong nanos = new AtomicLong();
    private final PublicHealthController controller =
            new PublicHealthController(endpoint, Duration.ofSeconds(5), nanos::get);

    private void answer(Status status) {
        IndicatedHealthDescriptor descriptor = mock(IndicatedHealthDescriptor.class);
        when(descriptor.getStatus()).thenReturn(status);
        when(endpoint.health()).thenReturn(descriptor);
    }

    @Test
    @DisplayName("Dentro del plazo, muchas llamadas leen el health una sola vez")
    void callsWithinTheTtlReadTheHealthOnce() {
        answer(Status.UP);

        for (int call = 0; call < 50; call++) {
            nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(50));
            assertEquals(HttpStatus.OK, controller.ping().getStatusCode());
        }

        verify(endpoint, times(1)).health();
    }

    @Test
    @DisplayName("Vencido el plazo se recalcula, y un DOWN nuevo se informa")
    void afterTheTtlTheHealthIsReadAgain() {
        answer(Status.UP);
        assertEquals(HttpStatus.OK, controller.ping().getStatusCode());

        answer(Status.DOWN);
        nanos.addAndGet(TimeUnit.SECONDS.toNanos(5));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, controller.ping().getStatusCode());
        verify(endpoint, times(2)).health();
    }

    @Test
    @DisplayName("Con plazo cero recalcula siempre")
    void aZeroTtlReadsEveryTime() {
        PublicHealthController uncached = new PublicHealthController(endpoint, Duration.ZERO, nanos::get);
        answer(Status.UP);

        uncached.ping();
        uncached.ping();

        verify(endpoint, times(2)).health();
    }
}
