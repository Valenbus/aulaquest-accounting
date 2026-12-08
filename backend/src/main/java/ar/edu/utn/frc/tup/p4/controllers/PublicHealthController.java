package ar.edu.utn.frc.tup.p4.controllers;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.contributor.Status;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Health check publico que usa la plataforma para verificar el alta en el
 * gateway (GET /api/accounting/public/ping). Es la unica ruta sin JWT del
 * servicio: devuelve solo el estado agregado de Actuator, sin detalles ni
 * datos de negocio.
 */
@RestController
@RequestMapping(value = "${app.api.public-path}", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Platform", description = "Health check for the platform onboarding")
public class PublicHealthController {

    /** Estado de salud que calcula Actuator. */
    private final HealthEndpoint healthEndpoint;

    /** Cuanto vale un estado calculado; cero recalcula en cada llamada. */
    private final Duration cacheTtl;

    /** Reloj del cache, en nanosegundos. */
    private final LongSupplier nanoClock;

    /** Ultimo estado calculado, con el momento en que se calculo. */
    private final AtomicReference<Reading> last = new AtomicReference<>();

    /**
     * Un estado y su instante en System.nanoTime.
     * @param status estado agregado de Actuator
     * @param readAtNanos cuando se calculo, en System.nanoTime
     */
    private record Reading(Status status, long readAtNanos) {
    }

    /**
     * Crea el controller.
     * @param endpoint estado de salud de Actuator
     * @param ttl cuanto vale un estado calculado (app.api.public-ping-cache-ttl)
     */
    @Autowired
    public PublicHealthController(HealthEndpoint endpoint,
                                  @Value("${app.api.public-ping-cache-ttl:5s}") Duration ttl) {
        this(endpoint, ttl, System::nanoTime);
    }

    /**
     * Crea el controller con un reloj propio, para los tests.
     * @param endpoint estado de salud de Actuator
     * @param ttl cuanto vale un estado calculado
     * @param clock reloj en nanosegundos
     */
    PublicHealthController(HealthEndpoint endpoint, Duration ttl, LongSupplier clock) {
        this.healthEndpoint = endpoint;
        this.cacheTtl = ttl;
        this.nanoClock = clock;
    }

    /**
     * Informa si el servicio esta listo.
     * @return 200 con status UP, o 503 con el estado real si algo esta caido
     */
    @GetMapping("/ping")
    @Operation(summary = "Public health check",
            description = "Aggregated health status only, for the platform onboarding checks.")
    public ResponseEntity<Map<String, String>> ping() {
        Status status = currentStatus();
        HttpStatus httpStatus = Status.UP.equals(status) ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(httpStatus).body(Map.of("status", status.getCode()));
    }

    // API-02: la ruta no tiene identidad ni limite de tasa, y el health usa un pool
    // de 2 conexiones con 4 s de espera. Recalcularlo en cada llamada dejaba que un
    // script lo saturara, el indicador de la base diera DOWN y Eureka (que lee el
    // mismo health) sacara la unica instancia. Con el estado guardado unos segundos,
    // golpear el ping no llega a la base. Dos llamadas a la vez al vencer el estado
    // pueden recalcularlo las dos: no importa, el limite es por tiempo.
    private Status currentStatus() {
        long now = nanoClock.getAsLong();
        Reading reading = last.get();
        if (reading != null && now - reading.readAtNanos() < cacheTtl.toNanos()) {
            return reading.status();
        }
        Status status = healthEndpoint.health().getStatus();
        last.set(new Reading(status, now));
        return status;
    }
}
